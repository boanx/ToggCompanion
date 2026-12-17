import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import type { D1Database, D1PreparedStatement, D1Result } from '../types.ts';

class SqliteD1PreparedStatement implements D1PreparedStatement {
  private readonly db: DatabaseSync;
  private readonly sql: string;
  private readonly boundValues: unknown[];

  constructor(db: DatabaseSync, sql: string, boundValues: unknown[] = []) {
    this.db = db;
    this.sql = sql;
    this.boundValues = boundValues;
  }

  bind(...values: unknown[]): D1PreparedStatement {
    return new SqliteD1PreparedStatement(this.db, this.sql, values);
  }

  private normalizedParams(): (string | number | bigint | Uint8Array | null)[] {
    return this.boundValues.map((v) => {
      if (v === undefined || v === null) return null;
      if (typeof v === 'boolean') return v ? 1 : 0;
      if (typeof v === 'string' || typeof v === 'number' || typeof v === 'bigint') return v;
      if (v instanceof Uint8Array) return v;
      return String(v);
    });
  }

  async first<T = Record<string, unknown>>(colName?: string): Promise<T | null> {
    const stmt = this.db.prepare(this.sql);
    const row = stmt.get(...this.normalizedParams()) as Record<string, unknown> | undefined;
    if (!row) return null;
    if (colName !== undefined) {
      return ((row[colName] ?? null) as unknown) as T;
    }
    return ({ ...row } as unknown) as T;
  }

  async all<T = Record<string, unknown>>(): Promise<D1Result<T>> {
    const stmt = this.db.prepare(this.sql);
    const rows = stmt.all(...this.normalizedParams()) as Record<string, unknown>[];
    return {
      results: rows.map((r) => ({ ...r } as unknown as T)),
      success: true,
      meta: { changes: 0 },
    };
  }

  async run(): Promise<D1Result> {
    const stmt = this.db.prepare(this.sql);
    const info = stmt.run(...this.normalizedParams());
    return {
      results: [],
      success: true,
      meta: {
        changes: Number(info.changes ?? 0),
        last_row_id: Number(info.lastInsertRowid ?? 0),
      },
    };
  }
}

export class LocalSqliteD1Database implements D1Database {
  private readonly db: DatabaseSync;

  constructor(filename = ':memory:') {
    this.db = new DatabaseSync(filename);
    this.db.exec('PRAGMA foreign_keys = ON;');
  }

  prepare(query: string): D1PreparedStatement {
    return new SqliteD1PreparedStatement(this.db, query);
  }

  async batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]> {
    this.db.exec('BEGIN IMMEDIATE;');
    try {
      const outputs: D1Result<T>[] = [];
      for (const stmt of statements) {
        const trimmed = (stmt as unknown as { sql: string }).sql.trim().toUpperCase();
        if (trimmed.startsWith('SELECT')) {
          outputs.push(await stmt.all<T>());
        } else {
          outputs.push((await stmt.run()) as D1Result<T>);
        }
      }
      this.db.exec('COMMIT;');
      return outputs;
    } catch (err) {
      this.db.exec('ROLLBACK;');
      throw err;
    }
  }

  async exec(query: string): Promise<{ count: number; duration: number }> {
    const start = Date.now();
    this.db.exec(query);
    return { count: 1, duration: Date.now() - start };
  }

  applyMigrationFile(filePath: string): void {
    const sql = readFileSync(filePath, 'utf8');
    this.db.exec(sql);
  }

  close(): void {
    this.db.close();
  }
}
