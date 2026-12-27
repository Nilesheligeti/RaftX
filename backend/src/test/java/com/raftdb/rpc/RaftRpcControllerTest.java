package com.raftdb.rpc;

import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class RaftRpcControllerTest {

    @Autowired
    private MockMvc mockMvc;

    // RaftNode is the RaftRpcHandler bean. Mocking it replaces the real Raft core
    // and still leaves a RaftNode bean for the other controllers.
    @MockBean
    private RaftNode handler;

    @Test
    void requestVoteDelegatesToHandlerAndReturnsItsReply() throws Exception {
        when(handler.handleRequestVote(any()))
                .thenReturn(new RequestVoteResponse(2, true));

        mockMvc.perform(post("/raft/request-vote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":2,"candidateId":2,"lastLogIndex":7,"lastLogTerm":1}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.term").value(2))
                .andExpect(jsonPath("$.voteGranted").value(true));

        ArgumentCaptor<RequestVoteRequest> captor = ArgumentCaptor.forClass(RequestVoteRequest.class);
        verify(handler).handleRequestVote(captor.capture());
        assertEquals(new RequestVoteRequest(2, 2, 7, 1), captor.getValue());
    }

    @Test
    void requestVoteCanReturnRejectedVote() throws Exception {
        when(handler.handleRequestVote(any()))
                .thenReturn(new RequestVoteResponse(5, false));

        mockMvc.perform(post("/raft/request-vote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":3,"candidateId":1,"lastLogIndex":0,"lastLogTerm":0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.term").value(5))
                .andExpect(jsonPath("$.voteGranted").value(false));
    }

    @Test
    void requestVoteWithInvalidBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc.perform(post("/raft/request-vote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":-1,"candidateId":2,"lastLogIndex":0,"lastLogTerm":0}
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/raft/request-vote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":1}
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/raft/request-vote")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not json"))
                .andExpect(status().isBadRequest());

        verify(handler, never()).handleRequestVote(any());
    }

    @Test
    void appendEntriesDelegatesEntriesToHandler() throws Exception {
        when(handler.handleAppendEntries(any()))
                .thenReturn(new AppendEntriesResponse(2, true, -1));

        mockMvc.perform(post("/raft/append-entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":2,"leaderId":1,"prevLogIndex":6,"prevLogTerm":1,
                                 "entries":[{"index":7,"term":2,
                                             "command":{"type":"PUT","key":"a","value":"1"}},
                                            {"index":8,"term":2,
                                             "command":{"type":"DELETE","key":"b","value":null}}],
                                 "leaderCommit":6}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.term").value(2))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.conflictIndex").value(-1));

        ArgumentCaptor<AppendEntriesRequest> captor = ArgumentCaptor.forClass(AppendEntriesRequest.class);
        verify(handler).handleAppendEntries(captor.capture());
        AppendEntriesRequest received = captor.getValue();
        assertEquals(2, received.term());
        assertEquals(1, received.leaderId());
        assertEquals(6, received.prevLogIndex());
        assertEquals(6, received.leaderCommit());
        assertEquals(List.of(
                new LogEntry(7, 2, Command.put("a", "1")),
                new LogEntry(8, 2, Command.delete("b"))
        ), received.entries());
    }

    @Test
    void appendEntriesHeartbeatDelegatesEmptyList() throws Exception {
        when(handler.handleAppendEntries(any()))
                .thenReturn(new AppendEntriesResponse(3, true, -1));

        mockMvc.perform(post("/raft/append-entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":3,"leaderId":2,"prevLogIndex":0,"prevLogTerm":0,
                                 "entries":[],"leaderCommit":0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        ArgumentCaptor<AppendEntriesRequest> captor = ArgumentCaptor.forClass(AppendEntriesRequest.class);
        verify(handler).handleAppendEntries(captor.capture());
        assertEquals(List.of(), captor.getValue().entries());
    }

    @Test
    void appendEntriesCanReturnRejectionWithConflictIndex() throws Exception {
        when(handler.handleAppendEntries(any()))
                .thenReturn(new AppendEntriesResponse(4, false, 5));

        mockMvc.perform(post("/raft/append-entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":4,"leaderId":1,"prevLogIndex":9,"prevLogTerm":3,
                                 "entries":[],"leaderCommit":8}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.term").value(4))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.conflictIndex").value(5));
    }

    @Test
    void appendEntriesWithInvalidBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc.perform(post("/raft/append-entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":1,"leaderId":0,"prevLogIndex":0,"prevLogTerm":0,
                                 "entries":[],"leaderCommit":0}
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/raft/append-entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":1,"leaderId":1,"prevLogIndex":0,"prevLogTerm":0,
                                 "entries":[{"index":0,"term":1,
                                             "command":{"type":"PUT","key":"a","value":"1"}}],
                                 "leaderCommit":0}
                                """))
                .andExpect(status().isBadRequest());

        verify(handler, never()).handleAppendEntries(any());
    }

    @Test
    void installSnapshotDelegatesToHandlerAndReturnsReply() throws Exception {
        when(handler.handleInstallSnapshot(any()))
                .thenReturn(new InstallSnapshotResponse(3, true));

        mockMvc.perform(post("/raft/install-snapshot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":3,"leaderId":1,"lastIncludedIndex":10,"lastIncludedTerm":2,
                                 "state":{"a":"1","b":"2"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.term").value(3))
                .andExpect(jsonPath("$.success").value(true));

        ArgumentCaptor<InstallSnapshotRequest> captor = ArgumentCaptor.forClass(InstallSnapshotRequest.class);
        verify(handler).handleInstallSnapshot(captor.capture());
        InstallSnapshotRequest received = captor.getValue();
        assertEquals(3, received.term());
        assertEquals(1, received.leaderId());
        assertEquals(10, received.lastIncludedIndex());
        assertEquals(2, received.lastIncludedTerm());
        assertEquals(Map.of("a", "1", "b", "2"), received.state());
    }

    @Test
    void installSnapshotWithInvalidBodyIsRejectedBeforeHandler() throws Exception {
        mockMvc.perform(post("/raft/install-snapshot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"term":3,"leaderId":1,"lastIncludedIndex":0,"lastIncludedTerm":2,"state":{}}
                                """))
                .andExpect(status().isBadRequest());

        verify(handler, never()).handleInstallSnapshot(any());
    }

    @Test
    void wrongHttpMethodIsRejected() throws Exception {
        mockMvc.perform(get("/raft/request-vote"))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(get("/raft/append-entries"))
                .andExpect(status().isMethodNotAllowed());
    }
}
