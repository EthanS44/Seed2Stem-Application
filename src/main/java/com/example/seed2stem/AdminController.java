package com.example.seed2stem;

import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;
import java.util.function.Supplier;

/** Developers' admin screen: act on other people's shifts, tasks and accounts. */
@Controller
@RequestMapping("/developer/admin")
public class AdminController {

    private static final List<AccountType> ROLES =
            List.of(AccountType.TECHNICIAN, AccountType.MANAGER, AccountType.DAVE, AccountType.DEVELOPER);

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    @GetMapping
    public String page(HttpSession session, Model model) {
        User dev = developer(session);
        if (dev == null) return redirectFor(session);

        List<AdminService.Person> people = adminService.people();
        model.addAttribute("people", people);
        model.addAttribute("me", dev);
        model.addAttribute("openTasks", adminService.openTasks());
        model.addAttribute("pausedRunIds", adminService.pausedRunIds());
        model.addAttribute("roles", ROLES);
        model.addAttribute("minPassword", AdminService.MIN_PASSWORD_LENGTH);
        model.addAttribute("clockedInCount", people.stream().filter(AdminService.Person::isClockedIn).count());
        model.addAttribute("lockedCount", people.stream().filter(p -> p.user().isLocked()).count());
        return "admin";
    }

    @PostMapping("/users/{id}/clock-in")
    public String clockIn(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Clocked in " + adminService.clockIn(id, developer(session)).getUser().getName() + ".");
    }

    @PostMapping("/users/{id}/clock-out")
    public String clockOut(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Clocked out " + adminService.clockOut(id, developer(session)).getUser().getName() + ".");
    }

    @PostMapping("/runs/{id}/end")
    public String endTask(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Ended " + adminService.endTask(id) + ".");
    }

    @PostMapping("/users/{id}/lock")
    public String lock(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Locked " + adminService.setLocked(id, true, developer(session)).getName()
                + ". They're signed out and can't sign in until it's unlocked.");
    }

    @PostMapping("/users/{id}/unlock")
    public String unlock(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Unlocked " + adminService.setLocked(id, false, developer(session)).getName() + ".");
    }

    @PostMapping("/users/{id}/role")
    public String role(@PathVariable Long id, @RequestParam(required = false) AccountType role,
                       HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> {
            User u = adminService.changeRole(id, role, developer(session));
            return u.getName() + " is now a " + roleName(u.getAccountType()) + ".";
        });
    }

    @PostMapping("/users/{id}/password")
    public String password(@PathVariable Long id, @RequestParam(required = false) String password,
                           HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Set a new password for " + adminService.setPassword(id, password, developer(session)).getName()
                + ". Share it with them; they can change it in Settings.");
    }

    @PostMapping("/users/{id}/delete")
    public String delete(@PathVariable Long id, HttpSession session, RedirectAttributes flash) {
        return act(session, flash, () -> "Deleted " + adminService.deleteUser(id, developer(session)) + "'s account.");
    }

    /** Runs an action for a developer and flashes its message, or the reason it was refused. */
    private String act(HttpSession session, RedirectAttributes flash, Supplier<String> action) {
        if (developer(session) == null) return redirectFor(session);
        try {
            flash.addFlashAttribute("success", action.get());
        } catch (AdminService.AdminException ex) {
            flash.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/developer/admin";
    }

    static String roleName(AccountType t) {
        String n = t.name().toLowerCase();
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    private static User developer(HttpSession session) {
        User user = (User) session.getAttribute("loggedInUser");
        return user != null && user.getAccountType() == AccountType.DEVELOPER ? user : null;
    }

    private static String redirectFor(HttpSession session) {
        return session.getAttribute("loggedInUser") == null
                ? "redirect:/auth/login" : "redirect:/dashboard/home-dashboard";
    }
}
