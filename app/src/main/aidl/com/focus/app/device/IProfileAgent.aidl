package com.focus.app.device;

interface IProfileAgent {
    String[] listApps();
    byte[] icon(String packageName);
    int act(String packageName, int action);
}
