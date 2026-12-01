package com.example.seed2stem;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Keeps the signed-in user current on every request: a role change takes effect
 * straight away, and someone whose account was locked or deleted is signed out.
 */
@Component
public class SessionUserInterceptor implements HandlerInterceptor {

    private final UserRepository userRepo;

    public SessionUserInterceptor(UserRepository userRepo) {
        this.userRepo = userRepo;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute("loggedInUser") instanceof User signedIn)) return true;

        User current = signedIn.getId() != null ? userRepo.findById(signedIn.getId()).orElse(null) : null;
        if (current == null || current.isLocked()) {
            session.invalidate();
            String msg = current == null ? "Your account was removed." : "This account is locked. Ask a developer to unlock it.";
            response.sendRedirect(request.getContextPath() + "/auth/login?error="
                    + URLEncoder.encode(msg, StandardCharsets.UTF_8));
            return false;
        }
        session.setAttribute("loggedInUser", current);
        return true;
    }
}
