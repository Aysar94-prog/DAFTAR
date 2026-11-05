package app.daftar.lock

/**
 * Root lock state (06 §3). A new process always starts in [Locked] (or [NeedsEnrollment] on first
 * run); only a correct PIN moves it to [Unlocked]. No financial screen is composed otherwise.
 */
enum class LockState { NeedsEnrollment, Locked, Unlocked }
