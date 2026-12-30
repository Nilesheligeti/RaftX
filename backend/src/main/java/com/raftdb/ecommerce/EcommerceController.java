package com.raftdb.ecommerce;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.raftdb.config.NodeProperties;
import com.raftdb.kv.KvClient;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.StateMachine;
import com.raftdb.workload.WorkloadControllerSupport;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * E-commerce inventory workload endpoints.
 *
 * Products live in isolated state-machine keys under
 * {@code ecommerce:product:<productId>}. Every mutation is a single Raft
 * command, so creating a product, updating stock and a purchase (check
 * availability + deduct stock) are each atomic in the replicated log.
 * The purchase read -> validate -> propose sequence runs under the leader's
 * operation lock and the whole request is forwarded to the leader when it
 * reaches a follower, so concurrent purchases cannot oversell stock.
 */
@RestController
@RequestMapping("/ecommerce")
public class EcommerceController extends WorkloadControllerSupport {

    public EcommerceController(RaftNode node, StateMachine stateMachine,
                               NodeProperties properties, KvClient kvClient) {
        super(node, stateMachine, properties, kvClient);
    }

    @PostMapping("/products")
    public ResponseEntity<?> createProduct(@RequestBody ProductCreateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower("POST", "/ecommerce/products", request);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("productId", request.productId());
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        if (request.name() == null || request.name().isBlank()) {
            return badRequest("name must not be blank");
        }
        if (request.name().length() > 200) {
            return badRequest("name must be at most 200 characters");
        }
        if (request.price() <= 0) {
            return badRequest("price must be positive");
        }
        if (request.stock() < 0) {
            return badRequest("stock must not be negative");
        }
        String key = productKey(request.productId());
        synchronized (operationLock) {
            if (store.read(key) != null) {
                return badRequest("Product already exists");
            }
            ProductState state = new ProductState(
                    request.productId(), request.name(), request.price(), request.stock());
            LogEntry entry = store.write(Command.put(key, serialize(state)));
            return ok(new ProductMutationResponse(
                    entry.index(), entry.term(), state.productId(), state.stock()));
        }
    }

    @PostMapping("/stock/update")
    public ResponseEntity<?> updateStock(@RequestBody StockUpdateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower("POST", "/ecommerce/stock/update", request);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("productId", request.productId());
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        if (request.delta() == 0) {
            return badRequest("delta must not be zero");
        }
        String key = productKey(request.productId());
        synchronized (operationLock) {
            ProductState state = readProduct(key);
            if (state == null) {
                return notFound("Product not found");
            }
            long newStock;
            try {
                newStock = Math.addExact(state.stock(), request.delta());
            } catch (ArithmeticException overflow) {
                return badRequest("Stock update overflows");
            }
            if (newStock < 0) {
                return badRequest("Insufficient stock");
            }
            ProductState updated = new ProductState(
                    state.productId(), state.name(), state.price(), newStock);
            LogEntry entry = store.write(Command.put(key, serialize(updated)));
            return ok(new ProductMutationResponse(entry.index(), entry.term(),
                    updated.productId(), updated.stock()));
        }
    }

    @PostMapping("/purchase")
    public ResponseEntity<?> purchase(@RequestBody PurchaseRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower("POST", "/ecommerce/purchase", request);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("productId", request.productId());
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        if (request.quantity() <= 0) {
            return badRequest("quantity must be positive");
        }
        String key = productKey(request.productId());
        synchronized (operationLock) {
            ProductState state = readProduct(key);
            if (state == null) {
                return notFound("Product not found");
            }
            if (request.quantity() > state.stock()) {
                return badRequest("Insufficient stock");
            }
            long totalPrice;
            try {
                totalPrice = Math.multiplyExact(state.price(), request.quantity());
            } catch (ArithmeticException overflow) {
                return badRequest("Total price overflows");
            }
            long remaining = state.stock() - request.quantity();
            ProductState updated = new ProductState(
                    state.productId(), state.name(), state.price(), remaining);
            LogEntry entry = store.write(Command.put(key, serialize(updated)));
            return ok(new PurchaseResponse(entry.index(), entry.term(),
                    updated.productId(), request.quantity(), remaining, totalPrice));
        }
    }

    @GetMapping("/products/{productId}")
    public ResponseEntity<?> getProduct(@PathVariable("productId") String productId) {
        ResponseEntity<?> forwarded = forwardIfFollower(
                "GET", "/ecommerce/products/" + productId, null);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("productId", productId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        ProductState state = readProduct(productKey(productId));
        if (state == null) {
            return notFound("Product not found");
        }
        return ok(state);
    }

    @GetMapping("/products/{productId}/availability")
    public ResponseEntity<?> checkAvailability(
            @PathVariable("productId") String productId,
            @RequestParam(name = "quantity", defaultValue = "1") long quantity) {
        ResponseEntity<?> forwarded = forwardIfFollower(
                "GET", "/ecommerce/products/" + productId + "/availability?quantity=" + quantity,
                null);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("productId", productId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        if (quantity <= 0) {
            return badRequest("quantity must be positive");
        }
        ProductState state = readProduct(productKey(productId));
        if (state == null) {
            return notFound("Product not found");
        }
        return ok(new AvailabilityResponse(
                state.productId(), state.stock() >= quantity, state.stock(), quantity));
    }

    private ProductState readProduct(String key) {
        String raw = store.read(key);
        if (raw == null) {
            return null;
        }
        try {
            return mapper.readValue(raw, ProductState.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Stored product is not valid JSON", error);
        }
    }

    private String serialize(ProductState state) {
        try {
            return mapper.writeValueAsString(state);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize product", error);
        }
    }

    private static String productKey(String productId) {
        return "ecommerce:product:" + productId;
    }

    public record ProductState(String productId, String name, long price, long stock) {
    }

    public record ProductCreateRequest(String productId, String name, long price, long stock) {
    }

    public record StockUpdateRequest(String productId, long delta) {
    }

    public record PurchaseRequest(String productId, long quantity) {
    }

    public record ProductMutationResponse(long index, long term, String productId, long stock) {
    }

    public record PurchaseResponse(long index, long term, String productId,
                                   long quantity, long remainingStock, long totalPrice) {
    }

    public record AvailabilityResponse(String productId, boolean available,
                                       long stock, long requestedQuantity) {
    }
}
