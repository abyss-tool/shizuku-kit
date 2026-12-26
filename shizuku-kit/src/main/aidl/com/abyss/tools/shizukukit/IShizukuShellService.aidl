package com.abyss.tools.shizukukit;

import android.os.Bundle;

/**
 * 运行在 Shizuku 服务端（uid 2000）的用户服务：以 argv 形式派生进程并回传结果。
 * 不接受 shell 字符串，所有调用方都必须已经通过 CommandPolicy。
 */
interface IShizukuShellService {
    /**
     * 执行命令。返回 Bundle 键：exit(int) / stdout(String) / stderr(String) / timedOut(boolean) /
     * truncated(boolean) / started(boolean) / duration(long)。进程无法启动时 started=false。
     */
    Bundle exec(in String[] argv, in String[] env, String cwd, long timeoutMs, int maxOutputBytes) = 1;

    /** 当前正在执行的命令数（诊断用）。 */
    int activeCount() = 2;

    void destroy() = 16777114;
}
