package com.raftdb.bank;

import com.raftdb.config.NodeProperties;
import com.raftdb.kv.KvClient;
import com.raftdb.kv.KvValueResponse;
import com.raftdb.kv.KvWriteResponse;
import com.raftdb.kv.NotLeaderException;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.ReadTimeoutException;
import com.raftdb.raft.StateMachine;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.concurrent.ExecutionException;

/**
 * Bank workload endpoints.
 *
 * Writes go through RaftNode.propose, so every bank change is replicated
 * through the Raft log and applied on all nodes.
 *
 * Operations are serialized by an operation lock: each request first reads
 * the current committed account state (a linearizable read), validates the
 * request against that state, and only then proposes the new value. Without
 * the lock, two concurrent deposits to the same account could read the same
 * balance and one deposit would be lost.
 *
 * Reads of account state use ReadIndex (linearizable reads). When this node
 * is not the leader, the read is forwarded to the leader.
 *
 * IMPORTANT: transfer is implemented as two consecutive replicated writes
 * (withdraw from the source account, then deposit to the destination).
 * It is not atomic because it is two separate log entries.
 */
@RestController
@RequestMapping("/bank")
public class BankController {

    private final RaftNode node;
    private final StateMachine stateMachine;
    private final NodeProperties properties;
    private final KvClient kvClient;

    /** Serializes read -> validate -> propose sequences. */
    private final Object operationLock = new Object();

    public BankController(RaftNode node, StateMachine stateMachine,
                          NodeProperties properties, KvClient kvClient) {
        this.node = node;
        this.stateMachine = stateMachine;
        this.properties = properties;
        this.kvClient = kvClient;
    }

    @PostMapping("/create-account")
    public ResponseEntity<?> createAccount(@RequestBody BankCreateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        int accountId = request.accountId();
        long initialBalance = request.initialBalance();
        if (accountId <= 0) {
            return badRequest("accountId must be positive");
        }
        if (initialBalance < 0) {
            return badRequest("initialBalance must not be negative");
        }
        String key = accountKey(accountId);
        synchronized (operationLock) {
            if (readAccountValue(key) != null) {
                return badRequest("Account already exists");
            }
            Command command = Command.put(key, String.valueOf(initialBalance));
            LogEntry entry = write(command);
            return ResponseEntity.ok(new BankOperationResponse(entry.index(), entry.term()));
        }
    }

    @PostMapping("/deposit")
    public ResponseEntity<?> deposit(@RequestBody BankDepositRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        int accountId = request.accountId();
        long amount = request.amount();
        if (accountId <= 0) {
            return badRequest("accountId must be positive");
        }
        if (amount <= 0) {
            return badRequest("amount must be positive");
        }
        String key = accountKey(accountId);
        synchronized (operationLock) {
            String current = readAccountValue(key);
            if (current == null) {
                return notFound("Account not found");
            }
            long balance = parseBalance(current);
            long newBalance = balance + amount;
            Command command = Command.put(key, String.valueOf(newBalance));
            LogEntry entry = write(command);
            return ResponseEntity.ok(new BankOperationResponse(entry.index(), entry.term()));
        }
    }

    @PostMapping("/withdraw")
    public ResponseEntity<?> withdraw(@RequestBody BankWithdrawRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        int accountId = request.accountId();
        long amount = request.amount();
        if (accountId <= 0) {
            return badRequest("accountId must be positive");
        }
        if (amount <= 0) {
            return badRequest("amount must be positive");
        }
        String key = accountKey(accountId);
        synchronized (operationLock) {
            String current = readAccountValue(key);
            if (current == null) {
                return notFound("Account not found");
            }
            long balance = parseBalance(current);
            if (amount > balance) {
                return badRequest("Insufficient balance");
            }
            long newBalance = balance - amount;
            Command command = Command.put(key, String.valueOf(newBalance));
            LogEntry entry = write(command);
            return ResponseEntity.ok(new BankOperationResponse(entry.index(), entry.term()));
        }
    }

    @PostMapping("/transfer")
    public ResponseEntity<?> transfer(@RequestBody BankTransferRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        int fromId = request.fromAccountId();
        int toId = request.toAccountId();
        long amount = request.amount();
        if (fromId <= 0) {
            return badRequest("fromAccountId must be positive");
        }
        if (toId <= 0) {
            return badRequest("toAccountId must be positive");
        }
        if (fromId == toId) {
            return badRequest("fromAccountId and toAccountId must differ");
        }
        if (amount <= 0) {
            return badRequest("amount must be positive");
        }
        String fromKey = accountKey(fromId);
        String toKey = accountKey(toId);
        synchronized (operationLock) {
            String fromCurrent = readAccountValue(fromKey);
            if (fromCurrent == null) {
                return notFound("Account not found");
            }
            String toCurrent = readAccountValue(toKey);
            if (toCurrent == null) {
                return notFound("Account not found");
            }
            long fromBalance = parseBalance(fromCurrent);
            long toBalance = parseBalance(toCurrent);
            if (amount > fromBalance) {
                return badRequest("Insufficient balance");
            }
            long newFrom = fromBalance - amount;
            long newTo = toBalance + amount;
            // Transfer is intentionally two separate replicated writes.
            Command fromCommand = Command.put(fromKey, String.valueOf(newFrom));
            write(fromCommand);
            Command toCommand = Command.put(toKey, String.valueOf(newTo));
            LogEntry toEntry = write(toCommand);
            return ResponseEntity.ok(new BankOperationResponse(toEntry.index(), toEntry.term()));
        }
    }

    @GetMapping("/balance")
    public ResponseEntity<?> getBalance(@RequestParam("accountId") int accountId) {
        if (accountId <= 0) {
            return badRequest("accountId must be positive");
        }
        String key = accountKey(accountId);
        // Linearizable read: ReadIndex on this node, or a forward to the leader.
        String current = readAccountValue(key);
        if (current == null) {
            return notFound("Account not found");
        }
        long balance = parseBalance(current);
        return ResponseEntity.ok(new BankBalanceResponse(accountId, balance));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private String accountKey(int accountId) {
        return "bank:account:" + accountId;
    }

    /**
     * Linearizable read of the current value stored under key.
     * Uses ReadIndex on this node; if this node is not the leader the read
     * is forwarded to the leader. Returns null when the key does not exist.
     */
    private String readAccountValue(String key) {
        try {
            node.readIndex().get();
        } catch (NotLeaderException notLeader) {
            return forwardAccountValue(key, notLeader.leaderId());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading account state", error);
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardAccountValue(key, notLeader.leaderId());
            }
            if (cause instanceof ReadTimeoutException) {
                throw new IllegalStateException(
                        "Read timed out before a majority confirmed leadership");
            }
            throw new IllegalStateException("Account read failed", cause);
        }
        return stateMachine.get(key);
    }

    /** Read the key on the leader over HTTP (the leader does a linearizable read). */
    private String forwardAccountValue(String key, int leaderId) {
        if (leaderId == -1 || leaderId == properties.getId()) {
            throw new IllegalStateException(
                    "This node is not the leader and no leader is known to read account " + key);
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            throw new IllegalStateException("Leader node " + leaderId + " is not in node.peers");
        }
        try {
            KvValueResponse value = kvClient.get(address, key);
            return value == null ? null : value.value();
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return null; // The key is absent at the leader's read index.
            }
            throw new IllegalStateException("Could not read account " + key + " from leader " + leaderId, error);
        } catch (RestClientException error) {
            throw new IllegalStateException("Could not read account " + key + " from leader " + leaderId, error);
        }
    }

    /**
     * Add a client command to the log as leader and wait for it to commit and
     * be applied. If this node is not the leader, the command is forwarded
     * to the leader (bank commands are always PUT commands).
     */
    private LogEntry write(Command command) {
        try {
            return node.propose(command).get();
        } catch (NotLeaderException notLeader) {
            return forwardWrite(command, notLeader.leaderId());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while proposing bank command", error);
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardWrite(command, notLeader.leaderId());
            }
            throw new IllegalStateException("Bank command failed", cause);
        }
    }

    /** Forward a bank command (always a PUT) to the leader over HTTP. */
    private LogEntry forwardWrite(Command command, int leaderId) {
        if (leaderId == -1 || leaderId == properties.getId()) {
            throw new IllegalStateException(
                    "This node is not the leader and no leader is known to write " + command.key());
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            throw new IllegalStateException("Leader node " + leaderId + " is not in node.peers");
        }
        try {
            KvWriteResponse response = kvClient.put(address, command.key(), command.value());
            return new LogEntry(response.index(), response.term(), command);
        } catch (RestClientException error) {
            throw new IllegalStateException("Could not forward bank write to leader " + leaderId, error);
        }
    }

    private long parseBalance(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Stored balance is not a number: " + value);
        }
    }

    // ------------------------------------------------------------------
    // Response helpers
    // ------------------------------------------------------------------

    private static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.badRequest().body(new BankErrorResponse(message));
    }

    private static ResponseEntity<?> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new BankErrorResponse(message));
    }

    // ------------------------------------------------------------------
    // Request and response records
    // ------------------------------------------------------------------

    public record BankCreateRequest(int accountId, long initialBalance) {
    }

    public record BankDepositRequest(int accountId, long amount) {
    }

    public record BankWithdrawRequest(int accountId, long amount) {
    }

    public record BankTransferRequest(int fromAccountId, int toAccountId, long amount) {
    }

    public record BankOperationResponse(long index, long term) {
    }

    public record BankBalanceResponse(int accountId, long balance) {
    }

    public record BankErrorResponse(String error) {
    }
}
