// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import { appendFile, writeFile } from 'fs/promises'

// Log file for progress visibility (tail -f /tmp/mcp-progress.log)
const LOG_FILE = process.env.MCP_LOG

// Write progress to stderr for terminal visibility
export function logProgress(message) {
  const timestamp = new Date().toISOString().substring(11, 19);
  process.stderr.write(`[${timestamp}] ${message}\n`);
}

// Throttled file logger - buffers messages and flushes periodically
class FileLogger {
  constructor(logFile, flushIntervalMs = 500) {
    this.logFile = logFile;
    this.buffer = [];
    this.flushInterval = flushIntervalMs;
    this.flushTimer = null;
    this.writing = false;
  }

  log(message) {
    if (!this.logFile) return;
    const timestamp = new Date().toISOString().substring(11, 19);
    this.buffer.push(`[${timestamp}] ${message}`);
    this.scheduleFlush();
  }

  scheduleFlush() {
    if (this.flushTimer) return;
    this.flushTimer = setTimeout(() => this.flush(), this.flushInterval);
  }

  async flush() {
    this.flushTimer = null;
    if (this.writing || this.buffer.length === 0) return;
    this.writing = true;
    const lines = this.buffer.splice(0);
    try {
      await appendFile(this.logFile, lines.join('\n') + '\n');
    } catch { /* ignore */ }
    this.writing = false;
    if (this.buffer.length > 0) this.scheduleFlush();
  }
}

let fileLogger = null;

export function logToFile(message) {
  if (!LOG_FILE) return;
  if (!fileLogger) {
    fileLogger = new FileLogger(LOG_FILE);
  }
  fileLogger.log(message);
}

export async function clearLogFile() {
  if (!LOG_FILE) return;
  try {
    await writeFile(LOG_FILE, '');
  } catch { /* ignore */ }
}
