package com.ofps.security;

import com.ofps.common.EmployeeStatuses;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.Collections;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        // Allow login with either username or email
        User user = userRepository.findByUsernameIgnoreCase(username)
                .or(() -> userRepository.findByEmailIgnoreCase(username))
                .orElseThrow(() -> new UsernameNotFoundException("User not found with username or email: " + username));

        java.util.List<SimpleGrantedAuthority> authorities = new java.util.ArrayList<>();
        boolean leaver = user.getRole() != Role.ADMIN
                && LeaverAccess.applies(user, employeeRepository.findByEmail(user.getEmail()).orElse(null));
        // someone who has left keeps no HR or manager access, whatever their login's role was
        authorities.add(new SimpleGrantedAuthority("ROLE_" + (leaver ? Role.EMPLOYEE : user.getRole()).name()));
        if (leaver) authorities.add(new SimpleGrantedAuthority(LeaverAccess.AUTHORITY));

        return new org.springframework.security.core.userdetails.User(
                user.getUsername(),
                user.getPassword(),
                leaver || isAccountEnabled(user),
                true, true, true,   // account / credentials not expired, not locked: not modelled here
                authorities);
    }

    /**
     * Whether this login may be used. There is no flag on the {@code users} table, so the
     * answer comes from the employee record the account belongs to. A login is switched off
     * when the person has LEFT the company, or HR has removed their record:
     * <ul>
     *   <li>status Terminated, Absconded or Deceased ({@link EmployeeStatuses#EXITED}); a leaver's own personal login is
     *       the exception and stays on, read-only ({@link LeaverAccess});</li>
     *   <li>removed to the Draft Box ({@code isDeleted}).</li>
     * </ul>
     * Both used to leave the login and the person's salary data fully reachable.
     *
     * <p>Deliberately narrow:
     * <ul>
     *   <li>ADMIN is never disabled this way — a mistaken status or removal on an
     *       administrator's own employee record must not lock the system out of its
     *       administrators.</li>
     *   <li>Notice Period and On Leave are still employed and keep access. Only the explicit
     *       exit statuses count, so an unknown, blank or missing status never locks anyone out.</li>
     *   <li>An account with no employee record (a self-registered user whose HR profile does
     *       not exist yet) stays enabled, as before.</li>
     * </ul>
     * Restoring the employee or changing the status back re-enables the login; because of the
     * filter's user cache, a change takes effect within {@code app.security.user-cache-ms} (30 s).
     * The person is told only "Invalid username or password" — the account state is checked
     * before the password, so saying more would reveal it to anyone who knows an email address.
     */
    private boolean isAccountEnabled(User user) {
        if (user.getRole() == Role.ADMIN) return true;
        return employeeRepository.findByEmail(user.getEmail())
                .map(employee -> !Boolean.TRUE.equals(employee.getIsDeleted())
                        && !EmployeeStatuses.isExited(employee.getStatus()))
                .orElse(true);
    }
}
