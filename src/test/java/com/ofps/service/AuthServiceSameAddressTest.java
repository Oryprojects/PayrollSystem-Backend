package com.ofps.service;

import com.ofps.model.AllowedEmail;
import com.ofps.model.User;
import com.ofps.repository.AllowedEmailRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The database's case-blind search compares upper case, so some look-alike letters find a real account: a dotless i
 * finds "i", a long s finds "s". Emailed codes must not be issued for such an address: it went to the look-alike and
 * was counted apart from the real address's codes.
 */
class AuthServiceSameAddressTest {

    private static final String STORED = "Kiran.Admin@OryFolks.com";

    private AuthService service;

    @BeforeEach
    void setUp() {
        UserRepository users = mock(UserRepository.class);
        AllowedEmailRepository allowed = mock(AllowedEmailRepository.class);
        User user = new User();
        user.setEmail(STORED);
        AllowedEmail entry = new AllowedEmail();
        entry.setEmail(STORED);
        // whatever is typed, "the database" finds this row, as a wider case-blind search would
        when(users.findByEmailIgnoreCase(anyString())).thenReturn(Optional.of(user));
        when(allowed.findByEmailIgnoreCase(anyString())).thenReturn(Optional.of(entry));
        service = new AuthService();
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "allowedEmailRepository", allowed);
    }

    @Test
    void capitalsAndSurroundingSpacesAreStillTheSameAddress() {
        for (String typed : new String[]{STORED, "kiran.admin@oryfolks.com", "  KIRAN.ADMIN@ORYFOLKS.COM  "}) {
            assertThat(service.userExistsByEmail(typed)).as(typed).isTrue();
            assertThat(service.isEmailWhitelisted(typed)).as(typed).isTrue();
        }
    }

    @Test
    void aLookAlikeLetterIsNotTheSameAddress() {
        String dotlessI = "kıran.admin@oryfolks.com";
        String longS = "kiran.admin@oryfolkſ.com";
        String kelvinSign = "Kiran.admin@oryfolks.com";
        for (String typed : new String[]{dotlessI, longS, kelvinSign, "kiran.admin@oryfolks.org"}) {
            assertThat(service.userExistsByEmail(typed)).as(typed).isFalse();
            assertThat(service.isEmailWhitelisted(typed)).as(typed).isFalse();
        }
    }
}
