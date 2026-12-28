# Concurrent Wikipedia Server

A Java server that lets many clients search and read Wikipedia at the same time. Clients send encrypted JSON requests over TCP, and the server handles login, caching, timeouts and usage statistics.

This was a course project for CPEN 221 (Software Construction) at the University of British Columbia, Fall 2026.

## How it works

| Part | What it does |
|---|---|
| [`WikiMediatorServer`](src/main/java/fsft/wikipedia/WikiMediatorServer.java) | Accepts connections, checks sessions, runs requests on worker threads and saves state to disk |
| [`WikiMediator`](src/main/java/fsft/wikipedia/WikiMediator.java) | Gets data from Wikipedia, uses the cache, records request history and runs structured queries |
| [`FSFTBuffer`](src/main/java/fsft/fsftbuffer/FSFTBuffer.java) | Thread-safe cache with a size limit and an expiry time |
| [`WikiQuery.g4`](src/main/antlr/fsft/wikipedia/grammar/WikiQuery.g4) | ANTLR grammar for the query language |

### Concurrency

- Each client connection has its own reader thread. Requests run on a separate fixed-size pool, so the server never runs more requests at once than the limit it was given.
- Responses are sent from another thread, so a slow client does not hold a request slot.
- A request can set a timeout. When the time is up, the task is cancelled and the client gets `Operation timed out`. Each request gets one response.
- No history lock is held during network calls, so one slow Wikipedia request does not block the others. The cost is that two clients asking for the same uncached page at the same moment may both download it.

### Cache

The cache holds up to 100 pages, and each page expires after 5 minutes. When it is full, the least recently used page is removed. Reading a page updates its last-used time but does not extend its expiry.

### Login and sessions

- Adding a user returns a random access token. Only a salted bcrypt hash of the token is kept.
- A client exchanges its token for a session key. Sessions expire after 15 seconds without a request by default, and each valid request renews the session.
- Users and request history are saved to `local/server-state.json` on shutdown and loaded on the next start.

### Structured queries

```text
get page where (category is 'Robotics' and title is 'Robot') asc
get author where category is 'Robotics'
```

`and` takes the intersection of two sets of pages, and `or` takes the union. For `and`, the server runs the cheaper side first and uses the other side as a filter, which avoids fetching large result sets.

## Requests

Each message is one line: a JSON object encrypted with AES and encoded in Base64. The first request on a new session is `initiate_session`:

```json
{"type": "initiate_session", "access_token": "..."}
```

After that, every request carries the session key and an `id`, with an optional `timeout` in seconds:

```json
{"id": "1", "type": "search", "session_key": "...", "searchTerm": "Robotics", "limit": 5, "timeout": 3}
```

| `type` | Other fields | Returns |
|---|---|---|
| `search` | `searchTerm`, `limit` | Matching page titles |
| `getPage` | `pageTitle` | Page text |
| `zeitgeist` | `duration` (seconds), `limit` | Most requested terms in that window |
| `peakLoad` | `duration` (seconds) | Most requests in any window of that length |
| `query` | `query` | Results of a structured query |

## Build and test

Requires JDK 25 and an internet connection, because many of the tests call the live Wikipedia API.

```bash
git clone https://github.com/HenryZhang762/concurrent-wikipedia-server.git
cd concurrent-wikipedia-server
./gradlew test
```

To start a server from Java:

```java
WikiMediatorServer server = new WikiMediatorServer(4949, 8); // port, max requests at once
String token = server.addUser("Henry123");
// ...
server.shutdown();
```

The tests cover cache expiry and eviction, concurrent access, session expiry, timeouts, saving and restoring state, and invalid queries.

## Limits

- The AES key is a fixed value in the source code and the provided cipher uses ECB mode. This is a learning project and is not secure enough for real use.
- Cancelling a request interrupts its thread, but a network call that ignores the interrupt can keep running for a while.

## Credits

Course staff provided the `cryptography` package, the `Bufferable` interface, the exception classes, the starting method signatures and the build file. `BlowfishCipher` is based on [jBCrypt](https://www.mindrot.org/projects/jBCrypt/) by Damien Miller. Wikipedia access uses [JWiki](https://github.com/fastily/jwiki).
