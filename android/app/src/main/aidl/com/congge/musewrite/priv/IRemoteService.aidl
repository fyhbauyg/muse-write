package com.congge.musewrite.priv;

interface IRemoteService {
    /** 执行一条 ASCII shell 命令：返回 "exitCode|base64(stdout)|base64(stderr)" */
    String exec(String command, long timeoutMs);
    void destroy();
}
