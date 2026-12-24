package com.ofps.security;

import com.ofps.common.EmployeeStatuses;
import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;

/**
 * Someone who has left keeps a read-only sign-in to their own payslips and the documents HR issued them (owner, 2026-12-13).
 * Whatever role the login had (Employee, HR, Manager), it then holds only the Employee role plus this access; an Admin login
 * is never turned into one. A record removed to the Draft Box gets nothing, and neither does one marked Deceased, where nobody
 * can rightly be the person signing in.
 */
public final class LeaverAccess {

    /** Held by the sign-in of someone who has left; {@link LeaverAccessInterceptor} limits what it reaches. */
    public static final String AUTHORITY = "ACCESS_LEAVER";

    private LeaverAccess() {
    }

    public static boolean applies(User user, Employee employee) {
        if (user == null || employee == null || user.getRole() == Role.ADMIN) return false;
        if (Boolean.TRUE.equals(employee.getIsDeleted())) return false;
        return EmployeeStatuses.isExited(employee.getStatus())
                && !"Deceased".equalsIgnoreCase(employee.getStatus().trim());
    }
}
