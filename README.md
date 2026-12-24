# Backend Setup and Run Instructions

Since `mvn` (Maven) is not installed globally on your machine, you must install it or use an IDE (like IntelliJ/Eclipse) that has it bundled.

## 1. Prerequisites
- **Java 17+** (Ensure `JAVA_HOME` is set).
- **Maven 3.8+** (Download from [maven.apache.org](https://maven.apache.org/download.cgi)).

## 2. Configuration
The app connects to **Neon** (managed cloud PostgreSQL) — the URL and username are
baked into `backend/src/main/resources/application.properties`. You only supply the
Neon role password, and it is **never committed**. For local dev, put it in the
gitignored `backend/application-local.properties` (loaded by the `local` profile):
```properties
DB_PASSWORD=<your-neon-role-password>
JWT_SECRET=<a-long-random-secret>
```
The active datasource (do not edit unless pointing at a different DB):
```properties
spring.datasource.url=jdbc:postgresql://<neon-pooler-host>/neondb?sslmode=require
spring.datasource.username=neondb_owner
spring.datasource.password=${DB_PASSWORD}
```

## 3. Running the Backend
Open a terminal in the `backend` folder and run (the `local` profile loads
`application-local.properties`):
```bash
mvn spring-boot:run -Dspring-boot.run.profiles=local
```
Or use the bundled wrapper: `./mvnw spring-boot:run -Dspring-boot.run.profiles=local`.

## 4. Default Users
The application will auto-seed the following users on startup:
| Role | Username | Email | Password |
|------|----------|-------|----------|
| Admin | `admin` | `admin@oryfolks.com` | `Admin@123` |
| HR | `hr` | `hr@oryfolks.com` | `Hr@123` |
| Manager | `manager` | `manager@oryfolks.com` | `Manager@123` |
| Employee | `employee` | `employee@oryfolks.com` | `Emp@123` |

## 5. Frontend Integration
The frontend has been updated to communicate with the backend on `http://localhost:8080`.
Make sure the backend is running before logging in.
