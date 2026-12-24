package com.ofps.service;

import com.ofps.common.EmployeeStatuses;
import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Who may be named as an employee's Reporting Manager: the sign-ins that can do a manager's work, which are the MANAGER
 * accounts and, for the people who have no manager above them, the ADMIN accounts. The Add Employee dropdown, the
 * dropdown in the bulk upload template and the server's checks all read this one list.
 */
@Service
public class ReportingManagerDirectory {

    private final UserRepository users;
    private final EmployeeRepository employees;

    public ReportingManagerDirectory(UserRepository users, EmployeeRepository employees) {
        this.users = users;
        this.employees = employees;
    }

    /** {@code email} is what gets stored; {@code role} is MANAGER or ADMIN; {@code employeeId} may be null. */
    public record Choice(String email, String name, String role, String employeeId) {}

    private record Entry(Choice choice, String username) {}

    /** Managers first, then Admins, each by name. Someone who has left cannot sign in, so is not offered. */
    public List<Choice> choices() {
        return entries().stream().map(Entry::choice).toList();
    }

    /** The login e-mail {@code value} names, by e-mail, username, employee ID or name, ignoring case. */
    public Optional<String> emailFor(String value) {
        if (value == null || value.isBlank()) return Optional.empty();
        String wanted = lower(value);
        List<Entry> all = entries();
        // e-mails first, so one manager's name can never take over another's address
        return all.stream().filter(e -> lower(e.choice().email()).equals(wanted)).findFirst()
                .or(() -> all.stream().filter(e -> lower(e.username()).equals(wanted)
                        || lower(e.choice().employeeId()).equals(wanted)
                        || lower(e.choice().name()).equals(wanted)).findFirst())
                .map(e -> e.choice().email());
    }

    /**
     * The e-mail to store for an employee whose Reporting Manager was entered as {@code value}.
     *
     * @param ownEmail      the employee's own e-mail, who cannot be their own manager
     * @param ownEmployeeId likewise their employee ID
     * @throws ResponseStatusException 400 for a missing value, one that names nobody on the list, or the employee themselves
     */
    public String require(String value, String ownEmail, String ownEmployeeId) {
        if (value == null || value.isBlank() || "-".equals(value.trim())) {
            throw refused("Reporting Manager is required.");
        }
        String entered = value.trim();
        if (entered.equalsIgnoreCase(ownEmail) || entered.equalsIgnoreCase(ownEmployeeId)) {
            throw refused("An employee cannot be their own reporting manager.");
        }
        String email = emailFor(entered).orElseThrow(() -> refused("Reporting Manager '" + entered + "' is not a manager. Use one of: "
                + choices().stream().map(Choice::email).collect(Collectors.joining(", ")) + "."));
        if (email.equalsIgnoreCase(ownEmail)) {
            throw refused("An employee cannot be their own reporting manager.");
        }
        return email;
    }

    private static ResponseStatusException refused(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private List<Entry> entries() {
        Map<String, Entry> byEmail = new LinkedHashMap<>();
        for (Role role : List.of(Role.MANAGER, Role.ADMIN)) {
            List<Entry> ofRole = new ArrayList<>();
            for (User user : users.findByRole(role)) {
                if (user.getEmail() == null || user.getEmail().isBlank()) continue;
                String email = user.getEmail().trim();
                Employee own = employees.findByEmailIgnoreCase(email).orElse(null);
                // the same rule as sign-in (CustomUserDetailsService): an Admin always can
                if (role != Role.ADMIN && own != null
                        && (Boolean.TRUE.equals(own.getIsDeleted()) || EmployeeStatuses.isExited(own.getStatus()))) {
                    continue;
                }
                String name = own != null && own.getName() != null ? own.getName() : user.getUsername();
                ofRole.add(new Entry(new Choice(email, name, role.name(), own != null ? own.getEmployeeId() : null),
                        user.getUsername()));
            }
            ofRole.sort(Comparator.comparing(e -> lower(e.choice().name())));
            ofRole.forEach(e -> byEmail.putIfAbsent(lower(e.choice().email()), e));
        }
        return new ArrayList<>(byEmail.values());
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
