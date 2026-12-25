CREATE TABLE payee (
  id TEXT PRIMARY KEY, bank_bin TEXT NOT NULL, account_no TEXT NOT NULL,
  display_name TEXT, nickname TEXT, name_checked_at INTEGER,
  is_pinned INTEGER NOT NULL DEFAULT 0, is_hidden INTEGER NOT NULL DEFAULT 0,
  UNIQUE (bank_bin, account_no));
CREATE TABLE category (
  id TEXT PRIMARY KEY, name TEXT NOT NULL UNIQUE, color TEXT NOT NULL, icon TEXT NOT NULL,
  keywords TEXT NOT NULL DEFAULT '', is_spending INTEGER NOT NULL DEFAULT 1,
  is_hidden INTEGER NOT NULL DEFAULT 0);
CREATE TABLE monthly_limit (
  category_id TEXT NOT NULL REFERENCES category(id) ON DELETE CASCADE,
  month TEXT NOT NULL, amount INTEGER NOT NULL CHECK (amount >= 0),
  PRIMARY KEY (category_id, month));
CREATE TABLE txn (
  id TEXT PRIMARY KEY, payee_id TEXT REFERENCES payee(id),
  category_id TEXT NOT NULL REFERENCES category(id),
  paid_amount INTEGER NOT NULL CHECK (paid_amount > 0),
  counted_amount INTEGER NOT NULL CHECK (counted_amount BETWEEN 0 AND paid_amount),
  status TEXT NOT NULL, origin TEXT NOT NULL, created_at INTEGER NOT NULL, month TEXT NOT NULL,
  source_bank TEXT, memo TEXT NOT NULL DEFAULT '', note TEXT NOT NULL DEFAULT '',
  search_text TEXT NOT NULL DEFAULT '',
  confirm_by INTEGER, opened_at INTEGER, settled_by TEXT, settled_at INTEGER);
CREATE INDEX ix_txn_month ON txn(month, created_at);
CREATE INDEX ix_txn_category ON txn(category_id, month);
CREATE INDEX ix_txn_payee ON txn(payee_id, created_at);
CREATE INDEX ix_txn_status ON txn(status, confirm_by);
CREATE TABLE bank_template (
  id TEXT PRIMARY KEY, bank_code TEXT NOT NULL, signature TEXT NOT NULL,
  columns TEXT NOT NULL, is_custom INTEGER NOT NULL DEFAULT 0);
CREATE TABLE statement_import (
  id TEXT PRIMARY KEY, template_id TEXT NOT NULL REFERENCES bank_template(id),
  file_hash TEXT NOT NULL UNIQUE, imported_at INTEGER NOT NULL);
CREATE TABLE statement_line (
  id INTEGER PRIMARY KEY,
  import_id TEXT NOT NULL REFERENCES statement_import(id) ON DELETE CASCADE,
  posted_at TEXT NOT NULL, amount INTEGER NOT NULL, description TEXT NOT NULL, bank_ref TEXT);
