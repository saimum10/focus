package com.focus.app.device;

import android.os.Bundle;

// Implemented by ShellUserService, which Shizuku runs in its own process with shell rights.
interface IShellService {
    Bundle run(long id, in String[] command, long timeoutMillis, int maxChars) = 1;

    void cancel(long id) = 2;

    // Transaction code reserved by Shizuku for stopping a user service.
    void destroy() = 16777114;
}
