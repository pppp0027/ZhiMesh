package com.pppp.zhimesh.common.platform.service;

record CacheChange(Kind kind, long id) {
    static final long FULL_REFRESH_ID = 0L;

    enum Kind { CONFIG, MODEL, PLATFORM }
}
