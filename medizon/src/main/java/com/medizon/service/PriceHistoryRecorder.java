package com.medizon.service;

import com.medizon.domain.Medicine;
import com.medizon.domain.PriceChange;
import com.medizon.domain.Store;
import com.medizon.domain.StoreItem;
import com.medizon.repository.PriceChangeRepository;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostCommitInsertEventListener;
import org.hibernate.event.spi.PostCommitUpdateEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.persister.entity.EntityPersister;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Keeps the record the price history is drawn from ({@link PriceChange}). It hooks into Hibernate, like
 * CatalogChangeWatcher, so every way a price is saved counts: the admin's product form, catalogue imports, a store
 * setting its own price. Each committed save of a product or a store listing is queued with the price it now has and
 * written a few seconds later in a transaction of its own; one that didn't change the price (most listing saves
 * only change the stock) is dropped. When tracking first starts, each product's current price is recorded as its
 * starting point.
 */
@Slf4j
@Component
public class PriceHistoryRecorder implements PostCommitInsertEventListener, PostCommitUpdateEventListener {

    /** A price as saved: {@code storeId} null for the master price. */
    record Seen(Long medicineId, Long storeId, BigDecimal price, BigDecimal mrp, LocalDateTime at) {}

    private record Key(Long medicineId, Long storeId) {}
    private record Last(BigDecimal price, BigDecimal mrp) {}

    private final EntityManagerFactory entityManagerFactory;
    private final EntityManager em;
    private final PriceChangeRepository changes;
    private final TransactionTemplate tx;
    private final Queue<Seen> queue = new ConcurrentLinkedQueue<>();
    /** The newest recorded price per product and store, so unchanged saves cost no query. */
    private final Map<Key, Last> last = new ConcurrentHashMap<>();

    public PriceHistoryRecorder(EntityManagerFactory entityManagerFactory, EntityManager em,
                                PriceChangeRepository changes, PlatformTransactionManager txManager) {
        this.entityManagerFactory = entityManagerFactory;
        this.em = em;
        this.changes = changes;
        this.tx = new TransactionTemplate(txManager);
    }

    @PostConstruct
    void register() {
        EventListenerRegistry registry = entityManagerFactory.unwrap(SessionFactoryImplementor.class)
                .getServiceRegistry().getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.POST_COMMIT_INSERT, this);
        registry.appendListeners(EventType.POST_COMMIT_UPDATE, this);
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        Class<?> c = persister.getMappedClass();
        return c == Medicine.class || c == StoreItem.class;
    }

    @Override public void onPostInsert(PostInsertEvent event) { seen(event.getEntity()); }
    @Override public void onPostUpdate(PostUpdateEvent event) { seen(event.getEntity()); }
    @Override public void onPostInsertCommitFailed(PostInsertEvent event) {}
    @Override public void onPostUpdateCommitFailed(PostUpdateEvent event) {}

    private void seen(Object entity) {
        try {
            LocalDateTime now = LocalDateTime.now();
            if (entity instanceof Medicine m && m.getId() != null && m.getPrice() != null) {
                queue.add(new Seen(m.getId(), null, m.getPrice(), m.getMrp(), now));
            } else if (entity instanceof StoreItem i && i.getMedicine() != null && i.getStore() != null) {
                queue.add(new Seen(i.getMedicine().getId(), i.getStore().getId(), i.getPrice(), null, now));
            }
        } catch (Exception e) {
            log.debug("Price change not queued: {}", e.getMessage());     // never in the way of the save itself
        }
    }

    /** Writes what was queued, leaving out saves that didn't change the price. */
    @Scheduled(fixedDelay = 5_000, initialDelay = 15_000)
    public void flush() {
        if (queue.isEmpty()) return;
        try {
            tx.executeWithoutResult(s -> {
                Seen seen;
                while ((seen = queue.poll()) != null) record(seen);
            });
        } catch (Exception e) {
            last.clear();       // what was cached may not have been saved
            log.warn("Could not save price changes: {}", e.getMessage());
        }
    }

    private void record(Seen s) {
        Key key = new Key(s.medicineId(), s.storeId());
        Last before = last.computeIfAbsent(key, this::lastSaved);
        boolean master = s.storeId() == null;
        BigDecimal mrp = master ? s.mrp() : null;
        if (before != null && same(before.price(), s.price()) && same(before.mrp(), mrp)) return;
        // A store that never had its own price and still has none: nothing to record
        if (before == null && s.price() == null) return;
        Store store = master ? null : em.getReference(Store.class, s.storeId());
        changes.save(new PriceChange(em.getReference(Medicine.class, s.medicineId()), store, s.price(), mrp, s.at()));
        last.put(key, new Last(s.price(), mrp));
    }

    /** The newest saved price for this product and store; null when there's none. */
    private Last lastSaved(Key key) {
        var rows = key.storeId() == null
                ? changes.latestMaster(key.medicineId(), PageRequest.of(0, 1))
                : changes.latestForStore(key.medicineId(), key.storeId(), PageRequest.of(0, 1));
        return rows.isEmpty() ? null : new Last(rows.get(0).getPrice(), rows.get(0).getMrp());
    }

    /** Equal amounts, whatever their scale (10.0 and 10.00), or both empty. */
    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? Objects.equals(a, b) : a.compareTo(b) == 0;
    }

    /** The first time tracking runs (and for products added while it was off): today's price is the starting point. */
    @EventListener(ApplicationReadyEvent.class)
    public void recordStartingPrices() {
        try {
            Integer n = tx.execute(s -> {
                LocalDateTime now = LocalDateTime.now();
                int count = 0;
                for (Medicine m : changes.untrackedMedicines()) {
                    if (m.getPrice() == null) continue;
                    changes.save(new PriceChange(m, null, m.getPrice(), m.getMrp(), now));
                    count++;
                }
                for (StoreItem i : changes.untrackedStorePrices()) {
                    changes.save(new PriceChange(i.getMedicine(), i.getStore(), i.getPrice(), null, now));
                    count++;
                }
                return count;
            });
            if (n != null && n > 0) log.info("Price history: recorded the starting price of {} product listing(s)", n);
        } catch (Exception e) {
            log.warn("Could not record starting prices: {}", e.getMessage());
        }
    }
}
