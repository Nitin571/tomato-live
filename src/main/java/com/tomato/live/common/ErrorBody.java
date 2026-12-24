package com.tomato.live.common;

import java.util.List;

public record ErrorBody(Detail error) {
    public record Detail(String code, String message, List<String> details, String requestId) {}

    public static ErrorBody of(String code, String message, List<String> details) {
        return new ErrorBody(new Detail(code, message, details, RequestIdFilter.current()));
    }
}
