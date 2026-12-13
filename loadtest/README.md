# Load test

Gatling simulation: `src/gatling/java/com/mint/load/TransferLoadSimulation.java` (Maven profile `load-test`,
not part of `verify`). It seeds 50 users x 20 accounts = 1,000 accounts through the API, then runs
50 virtual users for 60 seconds of transfers (10% immediately replayed with the same Idempotency-Key).

Rate limiting (10 transfers/min per user) is disabled for the benchmark with `MINT_RATE_LIMIT_ENABLED=false`;
otherwise 50 users could complete at most 500 transfers per minute.

```bash
docker run -d --name mint-load-pg -e POSTGRES_DB=mint -e POSTGRES_USER=mint -e POSTGRES_PASSWORD=mintpassword -p 55432:5432 postgres:16-alpine
docker run -d --name mint-load-redis -p 56379:6379 redis:7-alpine
./mvnw -B -DskipTests package
DB_PORT=55432 REDIS_PORT=56379 MINT_RATE_LIMIT_ENABLED=false java -jar target/mint-0.0.1-SNAPSHOT.jar &
./mvnw -B -Pload-test -DskipTests test-compile gatling:test -DbaseUrl=http://localhost:8080
docker exec -i mint-load-pg psql -U mint -d mint < loadtest/invariants.sql
```
