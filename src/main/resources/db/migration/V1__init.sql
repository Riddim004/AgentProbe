CREATE TABLE agent_run (
    id VARCHAR(36) NOT NULL,
    agent_name VARCHAR(64) NOT NULL,
    prompt_version VARCHAR(32) NULL,
    prompt_hash VARCHAR(64) NULL,
    model VARCHAR(64) NULL,
    input_json LONGTEXT NOT NULL,
    status VARCHAR(24) NOT NULL,
    state VARCHAR(24) NOT NULL,
    step_no INT NOT NULL DEFAULT 0,
    repair_count INT NOT NULL DEFAULT 0,
    messages_json LONGTEXT NULL,
    result_json LONGTEXT NULL,
    error_text TEXT NULL,
    lease_owner VARCHAR(96) NULL,
    lease_until DATETIME(3) NULL,
    total_prompt_tokens INT NOT NULL DEFAULT 0,
    total_completion_tokens INT NOT NULL DEFAULT 0,
    estimated_cost DECIMAL(12, 6) NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_run_status (status, updated_at),
    KEY idx_run_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE agent_step (
    id BIGINT NOT NULL AUTO_INCREMENT,
    run_id VARCHAR(36) NOT NULL,
    step_no INT NOT NULL,
    state VARCHAR(24) NOT NULL,
    model VARCHAR(64) NULL,
    reasoning LONGTEXT NULL,
    content LONGTEXT NULL,
    tool_calls_json LONGTEXT NULL,
    observation_json LONGTEXT NULL,
    prompt_tokens INT NOT NULL DEFAULT 0,
    completion_tokens INT NOT NULL DEFAULT 0,
    latency_ms INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_step_run_no (run_id, step_no),
    KEY idx_step_run (run_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE tool_call (
    id BIGINT NOT NULL AUTO_INCREMENT,
    run_id VARCHAR(36) NOT NULL,
    step_no INT NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    arguments_json LONGTEXT NULL,
    result_json LONGTEXT NULL,
    status VARCHAR(16) NOT NULL,
    error_text TEXT NULL,
    idempotency_key VARCHAR(64) NOT NULL,
    duration_ms INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_tool_idem (idempotency_key),
    KEY idx_tool_run (run_id, step_no)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE eval_run (
    id VARCHAR(36) NOT NULL,
    dataset_version VARCHAR(32) NULL,
    agent_version VARCHAR(32) NULL,
    prompt_version VARCHAR(32) NULL,
    model VARCHAR(64) NULL,
    status VARCHAR(16) NOT NULL,
    cases_total INT NOT NULL DEFAULT 0,
    cases_passed INT NOT NULL DEFAULT 0,
    metrics_json LONGTEXT NULL,
    baseline_id VARCHAR(36) NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_eval_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE eval_case_result (
    id BIGINT NOT NULL AUTO_INCREMENT,
    eval_run_id VARCHAR(36) NOT NULL,
    case_id VARCHAR(64) NOT NULL,
    run_id VARCHAR(36) NULL,
    passed TINYINT(1) NOT NULL DEFAULT 0,
    score DOUBLE NOT NULL DEFAULT 0,
    checks_json LONGTEXT NULL,
    speedup DOUBLE NULL,
    latency_ms INT NULL,
    prompt_tokens INT NULL,
    completion_tokens INT NULL,
    judge_score DOUBLE NULL,
    failure_reason TEXT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_eval_result_run (eval_run_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
