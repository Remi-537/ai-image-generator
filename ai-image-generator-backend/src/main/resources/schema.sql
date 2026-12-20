create database if not EXISTS curtain_studio;
use curtain_studio;

CREATE TABLE IF NOT EXISTS employees (
    id VARCHAR(36) PRIMARY KEY,
    username VARCHAR(40) NOT NULL UNIQUE,
    display_name VARCHAR(60) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    admin BOOLEAN NOT NULL,
    active BOOLEAN NOT NULL
);

CREATE TABLE IF NOT EXISTS employee_sessions (
    token_hash VARCHAR(64) PRIMARY KEY,
    employee_id VARCHAR(36) NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);

CREATE TABLE IF NOT EXISTS image_jobs (
    id VARCHAR(36) PRIMARY KEY,
    employee_id VARCHAR(36) NOT NULL,
    parent_id VARCHAR(36),
    scene_id VARCHAR(36) NOT NULL,
    fabric_id VARCHAR(36),
    sheer_id VARCHAR(36),
    model VARCHAR(12) NOT NULL,
    ratio VARCHAR(12) NOT NULL,
    prompt VARCHAR(600) NOT NULL,
    region VARCHAR(100),
    status VARCHAR(16) NOT NULL,
    remote_id VARCHAR(128),
    result_url VARCHAR(4096),
    error VARCHAR(240),
    created_at BIGINT NOT NULL,
    next_at BIGINT NOT NULL,
    INDEX image_jobs_owner_history (employee_id, created_at, id),
    INDEX image_jobs_schedule (status, next_at),
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);
