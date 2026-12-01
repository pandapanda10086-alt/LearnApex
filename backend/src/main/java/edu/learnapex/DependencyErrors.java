package edu.learnapex;

import java.util.Map;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class DependencyErrors {
    @ExceptionHandler({RedisConnectionFailureException.class, QueryTimeoutException.class})
    ResponseEntity<Map<String,String>> unavailable(RuntimeException failure) {
        String code = "SESSION_STORE_UNAVAILABLE";
        if (failure instanceof QueryTimeoutException
                && !(failure.getCause() instanceof io.lettuce.core.RedisCommandTimeoutException)) {
            code = "DEPENDENCY_TIMEOUT";
        }
        return ResponseEntity.status(503).body(Map.of("code",code));
    }
}
