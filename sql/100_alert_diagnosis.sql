CREATE TABLE IF NOT EXISTS alert_diagnosis (
    id BIGINT NOT NULL AUTO_INCREMENT,
    alert_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    session_id BIGINT NULL,
    summary VARCHAR(1000) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_alert_diagnosis_user (user_id, alert_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
