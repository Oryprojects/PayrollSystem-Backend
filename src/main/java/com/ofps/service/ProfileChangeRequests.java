package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.ProfileUpdateRequest;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Changes an employee asks for on My Profile and Admin decides on Approvals.
 *
 * The rules (2026-12-14):
 * <ul>
 *   <li>Bank name, account number and IFSC are ONE change. One row is stored per field, but the rows that are waiting are
 *       approved or rejected together: an IFSC must never be applied beside the account it does not belong to.</li>
 *   <li>A new request replaces the one that is waiting (status "Replaced"), so an older value can never be approved over a
 *       newer one.</li>
 *   <li>"Current value" always comes from the employee record, never from whoever sent the request.</li>
 * </ul>
 * Callers that write take the employee row's lock first ({@code EmployeeRepository.lockByEmployeeId}), so a new request and
 * Admin's decision take turns.
 */
@Service
public class ProfileChangeRequests {

    public static final String PENDING = "Pending";
    /** Set on a waiting request that a newer one took the place of. Nobody reviewed it. */
    public static final String REPLACED = "Replaced";
    public static final List<String> BANK_FIELDS = List.of("bankName", "bankAccountNumber", "ifscCode");
    private static final int BANK_NAME_MAX = 100;

    /** What a bank request did: the rows now waiting; empty when the waiting change was withdrawn. */
    public record BankChange(List<ProfileUpdateRequest> waiting) {
        public boolean withdrawn() { return waiting.isEmpty(); }
    }

    private final ProfileUpdateRequestRepository requests;
    private final EmployeeService employeeService;

    public ProfileChangeRequests(ProfileUpdateRequestRepository requests, EmployeeService employeeService) {
        this.requests = requests;
        this.employeeService = employeeService;
    }

    public static boolean isBankField(String field) {
        return BANK_FIELDS.stream().anyMatch(f -> f.equalsIgnoreCase(field));
    }

    public static String label(String field) {
        if (field == null) return "Field";
        if ("bankName".equalsIgnoreCase(field)) return "Bank Name";
        if ("bankAccountNumber".equalsIgnoreCase(field)) return "Bank Account Number";
        if ("ifscCode".equalsIgnoreCase(field)) return "IFSC Code";
        String spaced = field.replaceAll("([A-Z])", " $1");
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    /** What the employee record holds now for a field a request can change; "" for nothing, or a field it cannot change. */
    public static String onRecord(Employee e, String field) {
        Object value = switch (field == null ? "" : field.toLowerCase(Locale.ROOT)) {
            case "name" -> e.getName();
            case "firstname" -> e.getFirstName() != null ? e.getFirstName() : e.getName();
            case "lastname" -> e.getLastName();
            case "gender" -> e.getGender();
            case "maritalstatus" -> e.getMaritalStatus();
            case "relationship" -> e.getRelationship();
            case "phone" -> e.getPhone();
            case "address" -> e.getAddress();
            case "bankname" -> e.getBankName();
            case "bankaccountnumber" -> e.getBankAccountNumber();
            case "ifsccode" -> e.getIfscCode();
            case "bloodgroup" -> e.getBloodGroup();
            case "emergencycontact" -> e.getEmergencyContact();
            case "emergencycontactname" -> e.getEmergencyContactName();
            case "emergencycontactphone" -> e.getEmergencyContactPhone();
            case "pannumber", "pan" -> e.getPanNumber();
            case "uan" -> e.getUan();
            case "pfnumber" -> e.getPfNumber();
            case "dateofbirth" -> e.getDateOfBirth();
            default -> null;
        };
        return value == null ? "" : value.toString();
    }

    /** All of one person's waiting rows that match, newest first. */
    public List<ProfileUpdateRequest> waiting(String employeeId, java.util.function.Predicate<String> field) {
        return requests.findByEmployeeIdOrderByRequestedAtDesc(employeeId).stream()
                .filter(r -> PENDING.equalsIgnoreCase(r.getStatus()) && field.test(r.getFieldName()))
                .sorted(newestFirst())
                .toList();
    }

    public static Comparator<ProfileUpdateRequest> newestFirst() {
        return Comparator
                .comparing(ProfileUpdateRequest::getRequestedAt, Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
                .thenComparing(ProfileUpdateRequest::getId, Comparator.nullsFirst(Comparator.<Long>naturalOrder()))
                .reversed();
    }

    /** The newest of the given rows (already newest first) for each field: what a decision on the change applies. */
    public static List<ProfileUpdateRequest> newestPerField(List<ProfileUpdateRequest> newestFirst) {
        Map<String, ProfileUpdateRequest> byField = new LinkedHashMap<>();
        newestFirst.forEach(r -> byField.putIfAbsent(r.getFieldName().toLowerCase(Locale.ROOT), r));
        return new ArrayList<>(byField.values());
    }

    public void replace(List<ProfileUpdateRequest> rows) {
        LocalDateTime now = LocalDateTime.now();
        for (ProfileUpdateRequest r : rows) {
            r.setStatus(REPLACED);
            r.setReviewedAt(now);
            requests.save(r);
        }
    }

    /**
     * Puts a bank change in the queue. A field left out keeps what is already waiting for it, else what is on record, and the
     * whole result takes the place of the waiting change.
     */
    public BankChange submitBank(Employee employee, Map<String, String> sent, String reason) {
        Map<String, String> given = new LinkedHashMap<>();
        for (String field : BANK_FIELDS) {
            String value = sent.get(field) == null ? "" : sent.get(field).trim();
            if (value.isEmpty()) continue;
            if (field.equals("ifscCode")) value = value.toUpperCase(Locale.ROOT);
            if (field.equals("bankName") && value.length() > BANK_NAME_MAX) {
                throw refuse("Bank name must be at most " + BANK_NAME_MAX + " characters.");
            }
            employeeService.validateSelfServiceFieldUpdate(field.toLowerCase(Locale.ROOT), value, employee.getId());
            given.put(field, value);
        }
        if (given.isEmpty()) throw refuse("Enter the bank details you want to change.");

        List<ProfileUpdateRequest> waiting = waiting(employee.getEmployeeId(), ProfileChangeRequests::isBankField);
        Map<String, String> waitingValues = new LinkedHashMap<>();
        for (ProfileUpdateRequest r : newestPerField(waiting)) {
            BANK_FIELDS.stream().filter(f -> f.equalsIgnoreCase(r.getFieldName()))
                    .forEach(f -> waitingValues.put(f, r.getRequestedValue()));
        }

        Map<String, String> changes = new LinkedHashMap<>();
        for (String field : BANK_FIELDS) {
            String wanted = given.getOrDefault(field, waitingValues.getOrDefault(field, onRecord(employee, field)));
            if (!wanted.isEmpty() && !wanted.equals(onRecord(employee, field))) changes.put(field, wanted);
        }

        if (changes.containsKey("bankName") || changes.containsKey("ifscCode")) {
            String problem = com.ofps.common.BankIfsc.problem(changes.getOrDefault("bankName", onRecord(employee, "bankName")),
                    changes.getOrDefault("ifscCode", onRecord(employee, "ifscCode")));
            if (problem != null) throw refuse(problem + ".");
        }

        if (Objects.equals(changes, waitingValues)) {
            throw refuse(changes.isEmpty() ? "These are the bank details already on record."
                    : "This change is already waiting for Admin.");
        }
        replace(waiting);

        List<ProfileUpdateRequest> created = new ArrayList<>();
        changes.forEach((field, value) -> created.add(add(employee, field, value, reason)));
        return new BankChange(created);
    }

    /** One field that is not a bank detail: the new request takes the place of one waiting for the same field. */
    public ProfileUpdateRequest submitField(Employee employee, String field, String value, String reason) {
        replace(waiting(employee.getEmployeeId(), f -> f.equalsIgnoreCase(field)));
        return add(employee, field, value, reason);
    }

    private ProfileUpdateRequest add(Employee employee, String field, String value, String reason) {
        ProfileUpdateRequest row = ProfileUpdateRequest.builder()
                .employeeId(employee.getEmployeeId())
                .employeeName(employee.getName())
                .fieldName(field)
                .fieldDisplayName(label(field))
                .currentValue(onRecord(employee, field))
                .requestedValue(value)
                .reason(reason)
                .status(PENDING)
                .requestedAt(LocalDateTime.now())
                .build();
        ProfileUpdateRequest saved = requests.save(row);
        return saved != null ? saved : row;
    }

    /** How many decisions wait for Admin: a person's bank change counts once however many fields it has. */
    public static long countWaiting(ProfileUpdateRequestRepository requests) {
        List<ProfileUpdateRequest> bank = requests.findByStatus(PENDING).stream()
                .filter(r -> isBankField(r.getFieldName())).toList();
        long people = bank.stream().map(ProfileUpdateRequest::getEmployeeId).distinct().count();
        return requests.countByStatus(PENDING) - bank.size() + people;
    }

    /** Other people whose record has this account number: Admin is warned, not stopped (a joint account can be genuine). */
    public static List<Employee> othersWithAccount(EmployeeRepository employees, String account, String employeeId) {
        if (account == null || account.isBlank()) return List.of();
        return employees.findByBankAccountNumberIn(List.of(account.trim())).stream()
                .filter(e -> e.getDeletedAt() == null && !Objects.equals(e.getEmployeeId(), employeeId))
                .toList();
    }

    private static ResponseStatusException refuse(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
