package com.laoyu.fileassistant;

interface IShellService {
    String exec(String command);
    int getUid();
    void destroyService();
}
