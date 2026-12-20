package com.aiops.common;

/** 业务异常，带一个直接回给前端的错误码。 */
public class BizException extends RuntimeException {
    private final int code;
    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
