ALTER TABLE eval_case_result
    ADD COLUMN estimated_cost DECIMAL(12, 6) NOT NULL DEFAULT 0 AFTER judge_score;
