package com.medizon.service;

import com.medizon.domain.Address;
import com.medizon.domain.CartItem;
import com.medizon.domain.User;
import org.hibernate.event.spi.PostUpdateEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A change to the cart alone is told apart, so the app corrects its counts instead of loading the page again. */
class LiveUpdatesTest {

    private final LiveUpdates live = new LiveUpdates(null, mock(NotificationPush.class));
    private final User asha = user(1L), ravi = user(2L);

    @Test
    void cartChangeIsNewerOnlyForPagesThatShowTheCart() {
        CartItem line = new CartItem();
        line.setUser(asha);
        saved(line);
        assertThat(live.version(asha)).isPositive();
        assertThat(live.versionBesidesCart(asha)).isZero();
        assertThat(live.version(ravi)).isZero();
    }

    @Test
    void anyOtherChangeCountsForBoth() {
        Address home = new Address();
        home.setUser(asha);
        saved(home);
        assertThat(live.versionBesidesCart(asha)).isPositive().isEqualTo(live.version(asha));
    }

    private void saved(Object entity) {
        PostUpdateEvent event = mock(PostUpdateEvent.class);
        when(event.getEntity()).thenReturn(entity);
        live.onPostUpdate(event);
    }

    private static User user(long id) {
        User u = new User();
        u.setId(id);
        return u;
    }
}
