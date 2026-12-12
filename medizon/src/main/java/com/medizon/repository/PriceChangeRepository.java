package com.medizon.repository;

import com.medizon.domain.Medicine;
import com.medizon.domain.PriceChange;
import com.medizon.domain.StoreItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PriceChangeRepository extends JpaRepository<PriceChange, Long> {

    /** The master price's changes, oldest first. */
    @Query("select c from PriceChange c where c.medicine.id = :medicineId and c.store is null order by c.changedAt, c.id")
    List<PriceChange> master(@Param("medicineId") Long medicineId);

    /** One store's own price for the product, oldest first. */
    @Query("select c from PriceChange c where c.medicine.id = :medicineId and c.store.id = :storeId order by c.changedAt, c.id")
    List<PriceChange> forStore(@Param("medicineId") Long medicineId, @Param("storeId") Long storeId);

    @Query("select c from PriceChange c where c.medicine.id = :medicineId and c.store is null order by c.changedAt desc, c.id desc")
    List<PriceChange> latestMaster(@Param("medicineId") Long medicineId, org.springframework.data.domain.Pageable page);

    @Query("select c from PriceChange c where c.medicine.id = :medicineId and c.store.id = :storeId order by c.changedAt desc, c.id desc")
    List<PriceChange> latestForStore(@Param("medicineId") Long medicineId, @Param("storeId") Long storeId,
                                     org.springframework.data.domain.Pageable page);

    /** Products whose master price has no record yet: the starting point when tracking begins. */
    @Query("select m from Medicine m where not exists (select c.id from PriceChange c where c.medicine = m and c.store is null)")
    List<Medicine> untrackedMedicines();

    /** Store listings with their own price that has no record yet. */
    @Query("""
            select i from StoreItem i where i.price is not null and not exists
              (select c.id from PriceChange c where c.medicine = i.medicine and c.store = i.store)""")
    List<StoreItem> untrackedStorePrices();
}
