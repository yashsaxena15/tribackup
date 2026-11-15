package com.tribackup.app.shell;

import android.os.ParcelFileDescriptor;

// Runs inside the Shizuku-spawned process with shell (ADB) or root privileges.
interface IShellService {
    // Reserved transaction code Shizuku uses to tear the service down.
    void destroy() = 16777114;

    // Returns [exitCode, stdout, stderr].
    String[] exec(String cmd) = 1;

    // Starts cmd and returns a pipe carrying its stdout. Call waitFor(token) after EOF.
    ParcelFileDescriptor execRead(String cmd, int token) = 2;

    // Starts cmd and returns a pipe feeding its stdin. Close it, then call waitFor(token).
    ParcelFileDescriptor execWrite(String cmd, int token) = 3;

    // Waits for the streamed process. Returns [exitCode, stderr].
    String[] waitFor(int token) = 4;
}
