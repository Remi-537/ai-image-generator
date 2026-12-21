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

CREATE TABLE IF NOT EXISTS employee_deletions (
    employee_id VARCHAR(36) PRIMARY KEY,
    deleted_at BIGINT NOT NULL,
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);

CREATE TABLE IF NOT EXISTS image_jobs (
    id VARCHAR(36) PRIMARY KEY,
    employee_id VARCHAR(36) NOT NULL,
    parent_id VARCHAR(36),
    scene_id VARCHAR(36),
    fabric_id VARCHAR(36),
    sheer_id VARCHAR(36),
    model VARCHAR(12) NOT NULL,
    ratio VARCHAR(12) NOT NULL,
    prompt VARCHAR(600) NOT NULL,
    region VARCHAR(100),
    status VARCHAR(16) NOT NULL,
    result_url VARCHAR(4096),
    error VARCHAR(240),
    created_at BIGINT NOT NULL,
    next_at BIGINT NOT NULL,
    INDEX image_jobs_owner_history (employee_id, created_at, id),
    INDEX image_jobs_schedule (status, next_at),
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);

CREATE TABLE IF NOT EXISTS chat_conversations (
    id VARCHAR(36) PRIMARY KEY,
    employee_id VARCHAR(36) NOT NULL,
    title VARCHAR(120) NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    INDEX chat_conversations_history (employee_id, updated_at, id),
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);

CREATE TABLE IF NOT EXISTS chat_messages (
    id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL,
    employee_id VARCHAR(36) NOT NULL,
    sequence_no BIGINT NOT NULL,
    text_content MEDIUMTEXT NOT NULL,
    active_reply_id VARCHAR(36),
    created_at BIGINT NOT NULL,
    UNIQUE (conversation_id, sequence_no),
    FOREIGN KEY (conversation_id) REFERENCES chat_conversations(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS chat_replies (
    id VARCHAR(36) PRIMARY KEY,
    message_id VARCHAR(36) NOT NULL,
    conversation_id VARCHAR(36) NOT NULL,
    employee_id VARCHAR(36) NOT NULL,
    version_no INT NOT NULL,
    client_request_id VARCHAR(80) NOT NULL,
    thinking BOOLEAN NOT NULL,
    search_enabled BOOLEAN NOT NULL,
    status VARCHAR(16) NOT NULL,
    answer MEDIUMTEXT NOT NULL,
    provider_blocks MEDIUMTEXT,
    error_code VARCHAR(48),
    revision BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    UNIQUE (employee_id, client_request_id),
    UNIQUE (message_id, version_no),
    INDEX chat_replies_queue (status, updated_at, id),
    INDEX chat_replies_conversation (conversation_id, status),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS chat_attachments (
    id VARCHAR(36) PRIMARY KEY,
    employee_id VARCHAR(36) NOT NULL,
    original_name VARCHAR(240) NOT NULL,
    media_type VARCHAR(120) NOT NULL,
    byte_size BIGINT NOT NULL,
    thumbnail BOOLEAN NOT NULL,
    provider_file_id VARCHAR(160) NOT NULL,
    provider_expires_at BIGINT,
    created_at BIGINT NOT NULL,
    INDEX chat_attachments_expiry (created_at, id),
    FOREIGN KEY (employee_id) REFERENCES employees(id)
);

CREATE TABLE IF NOT EXISTS chat_message_attachments (
    message_id VARCHAR(36) NOT NULL,
    attachment_id VARCHAR(36) NOT NULL,
    position_no INT NOT NULL,
    PRIMARY KEY (message_id, attachment_id),
    INDEX chat_attachment_references (attachment_id),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (attachment_id) REFERENCES chat_attachments(id)
);

CREATE TABLE IF NOT EXISTS chat_image_turns (
    message_id VARCHAR(36) PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL UNIQUE,
    employee_id VARCHAR(36) NOT NULL,
    conversation_id VARCHAR(36) NOT NULL,
    client_request_id VARCHAR(80) NOT NULL,
    request_json TEXT NOT NULL,
    asset_ids TEXT NOT NULL,
    rewritten_prompt TEXT,
    UNIQUE (employee_id, client_request_id),
    INDEX chat_image_turns_conversation (conversation_id),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (job_id) REFERENCES image_jobs(id)
);

CREATE TABLE IF NOT EXISTS chat_composer_modes (
    conversation_id VARCHAR(36) PRIMARY KEY,
    mode VARCHAR(8) NOT NULL,
    FOREIGN KEY (conversation_id) REFERENCES chat_conversations(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS chat_image_revisions (
    revision_message_id VARCHAR(36) PRIMARY KEY,
    root_message_id VARCHAR(36) NOT NULL,
    INDEX chat_image_revisions_root (root_message_id),
    FOREIGN KEY (revision_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
    FOREIGN KEY (root_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS chat_turn_links (
    message_id VARCHAR(36) PRIMARY KEY,
    conversation_id VARCHAR(36) NOT NULL,
    parent_message_id VARCHAR(36),
    parent_reply_id VARCHAR(36),
    edit_source_id VARCHAR(36),
    INDEX chat_turn_links_conversation (conversation_id),
    FOREIGN KEY (message_id) REFERENCES chat_messages(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS chat_active_turns (
    conversation_id VARCHAR(36) PRIMARY KEY,
    message_id VARCHAR(36) NOT NULL,
    FOREIGN KEY (conversation_id) REFERENCES chat_conversations(id) ON DELETE CASCADE
);
