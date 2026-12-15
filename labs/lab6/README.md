## Lab 6 Design Questions

1. **How should the client react if there are no servers running?**
   - **Fail-fast via consumer check:** Before publishing, the client checks `channel.consumerCount("rpc_queue")` (and handles missing-queue exceptions). If the count is `0`, it immediately throws an `IllegalStateException` instead of blocking indefinitely.
   - **Message TTL / Mandatory routing:** Setting per-message `expiration` (TTL) ensures that if a server crashes mid-flight, stale requests expire rather than piling up in the queue.

2. **Should a client have some kind of timeout for the RPC?**
   - **Yes.** Network calls in distributed systems must be bounded to prevent thread exhaustion and cascading failures.
   - The client uses `CompletableFuture.get(timeoutMs, TimeUnit.MILLISECONDS)` and removes the `correlationId` from `pendingRequests` inside a `finally` block on `TimeoutException` to prevent memory leaks from late responses.

3. **If the server malfunctions and raises an exception, should it be forwarded to the client?**
   - **Yes, as a structured error payload.** Rather than crashing or requeuing malformed ("poison") messages in an infinite loop, the server catches exceptions, sends an explicit `ERROR:<reason>` response back to `replyTo` with the matching `correlationId`, and acknowledges (`basicAck`) the original delivery so the client fails fast.

4. **Protecting against invalid incoming messages before processing:**
   - The server validates message format (`NumberFormatException` on integer parsing) and enforces strict input bounds (`0 <= n <= 40` to guard against $O(2^n)$ recursive CPU exhaustion) before invoking business logic, rejecting invalid payloads immediately.