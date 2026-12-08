-- Schema version 1. Schema.ensure runs every statement at startup, so each one must be repeatable.
-- A statement ends with a semicolon at the end of a line. Keep Schema.COLUMNS in step with this file.

CREATE TABLE IF NOT EXISTS server_meta (
  name VARCHAR(64) NOT NULL,
  value VARCHAR(255) NOT NULL,
  PRIMARY KEY (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS users (
  username VARCHAR(64) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS profiles (
  username VARCHAR(64) NOT NULL,
  display_name VARCHAR(64) NOT NULL,
  avatar_file_id CHAR(36) NULL,
  cover_file_id CHAR(36) NULL,
  birth_date DATE NULL,
  gender VARCHAR(10) NULL CHECK (gender IN ('male','female','other')),
  bio VARCHAR(255) NULL,
  PRIMARY KEY (username),
  FOREIGN KEY (username) REFERENCES users (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS friendships (
  seq BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
  user_a VARCHAR(64) NOT NULL,
  user_b VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (user_a, user_b),
  FOREIGN KEY (user_a) REFERENCES users (username),
  FOREIGN KEY (user_b) REFERENCES users (username),
  CHECK (user_a < user_b)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS friend_requests (
  seq BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
  from_user VARCHAR(64) NOT NULL,
  to_user VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (from_user, to_user),
  FOREIGN KEY (from_user) REFERENCES users (username),
  FOREIGN KEY (to_user) REFERENCES users (username),
  CHECK (from_user <> to_user)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS chat_groups (
  seq BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
  id VARCHAR(64) NOT NULL,
  name VARCHAR(255) NOT NULL,
  owner VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  FOREIGN KEY (owner) REFERENCES users (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS group_members (
  group_id VARCHAR(64) NOT NULL,
  username VARCHAR(64) NOT NULL,
  join_order INT NOT NULL,
  PRIMARY KEY (group_id, username),
  FOREIGN KEY (group_id) REFERENCES chat_groups (id) ON DELETE CASCADE,
  FOREIGN KEY (username) REFERENCES users (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- No foreign key on sender: history outlives accounts and holds system messages.
-- payload is the exact JsonCodec.encode string.
CREATE TABLE IF NOT EXISTS messages (
  id BIGINT NOT NULL AUTO_INCREMENT,
  conversation_id VARCHAR(160) NOT NULL,
  type VARCHAR(32) NOT NULL,
  sender VARCHAR(64) NULL,
  content TEXT NULL,
  sent_at BIGINT NULL,
  payload MEDIUMTEXT NOT NULL,
  PRIMARY KEY (id),
  INDEX idx_messages_conv (conversation_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS files (
  seq BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
  file_id CHAR(36) NOT NULL,
  conversation_id VARCHAR(160) NOT NULL,
  uploader VARCHAR(64) NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  mime TEXT NULL,
  size BIGINT NOT NULL,
  kind TEXT NULL,
  caption TEXT NULL,
  uploaded_at BIGINT NOT NULL,
  PRIMARY KEY (file_id),
  FOREIGN KEY (uploader) REFERENCES users (username),
  INDEX idx_files_conv (conversation_id, uploaded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
