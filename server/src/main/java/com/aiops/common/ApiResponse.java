package com.aiops.common;

import lombok.Getter;
import lombok.Setter;

/** 所有接口统一的返回格式：code + message + data。 */
public class ApiResponse<T> {

    @Getter @Setter
    private int code;
    @Getter @Setter
    private String message;
    @Getter @Setter
    private T data;

    public ApiResponse() {
    }

    public ApiResponse(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }

    @Override
    public String toString() {
        return "ApiResponse{code=" + code + ", message=" + message + ", data=" + data + "}";
    }
}
