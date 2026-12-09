package io.surveyjs.demo;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Demo only: records-edit's "Fail the next write" sends its next write to /api/orders with X-Demo-Fail, and this
 * answers it with 503 before it reaches the controller, so the page can show what a failed write does. Nothing is
 * written. web/WebConfig adds it in every mode, as the reference does. Delete this class (and its line in WebConfig)
 * when you copy an example.
 */
public class DemoFailWriteInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // POST /api/orders, PATCH and DELETE /api/orders/{id}; never a read, such as POST /api/orders/query
        String path = request.getRequestURI();
        boolean write = switch (request.getMethod()) {
            case "POST" -> path.equals("/api/orders");
            case "PATCH", "DELETE" -> path.startsWith("/api/orders/");
            default -> false;
        };
        if (write && request.getHeader("X-Demo-Fail") != null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The demo failed this write on purpose");
        }
        return true;
    }
}
