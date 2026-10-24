-- Local development bootstrap for AgentProbe.
-- Run as a MySQL administrator: mysql -h 127.0.0.1 -P 3307 -u root -p < scripts/bootstrap.sql
--
-- These are demo credentials. Change them before using this project anywhere
-- beyond localhost, and keep the matching values in .env.

CREATE DATABASE IF NOT EXISTS agent_probe
    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS shop
    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'agent_app'@'%' IDENTIFIED BY 'agent_app_pw';
CREATE USER IF NOT EXISTS 'agent_ro'@'%' IDENTIFIED BY 'agent_ro_pw';
CREATE USER IF NOT EXISTS 'agent_sandbox'@'%' IDENTIFIED BY 'agent_sandbox_pw';

-- Application schema + demo seeding (the seeder creates tables and data).
GRANT ALL PRIVILEGES ON `agent_probe`.* TO 'agent_app'@'%';
GRANT ALL PRIVILEGES ON `shop`.* TO 'agent_app'@'%';

-- Production read path: no writes, no DDL, no file access.
GRANT SELECT, SHOW VIEW ON `shop`.* TO 'agent_ro'@'%';

-- Sandbox path: can read source tables and fully manage its own disposable databases.
GRANT SELECT ON `shop`.* TO 'agent_sandbox'@'%';
GRANT ALL PRIVILEGES ON `agent_sandbox_%`.* TO 'agent_sandbox'@'%';

FLUSH PRIVILEGES;
