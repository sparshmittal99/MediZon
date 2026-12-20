package com.medizon.api;

import com.medizon.ai.GeminiClient;
import com.medizon.ai.MedicinePhotoReader;
import com.medizon.ai.PhotoThrottle;
import com.medizon.domain.IdMask;
import com.medizon.dto.Product;
import com.medizon.service.CatalogService;
import com.medizon.service.CurrentUser;
import com.medizon.web.DeliveryLocations;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Suggestions for the search box while the shopper types, priced and stocked for their delivery location. Open to
 * visitors, like the shop. Links are relative to the site (the page adds its base) and use masked ids.
 *
 * <p>Search by camera: {@code POST /api/search/photo} reads the medicine in a photo of its strip or box (Gemini) and
 * finds it in the catalogue, by brand first, then by salt. The search bar and the chat both use it.
 */
@Slf4j
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
public class SearchApi {

    private static final int MAX_QUERY = 80;
    private static final int LIMIT = 8;
    private static final long MAX_PHOTO = 5L * 1024 * 1024;
    private static final Set<String> PHOTO_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif");

    private final CatalogService catalog;
    private final DeliveryLocations deliveryLocations;
    private final MedicinePhotoReader photoReader;
    private final PhotoThrottle photoThrottle;
    private final CurrentUser currentUser;

    @GetMapping("/suggest")
    public Map<String, Object> suggest(@RequestParam(defaultValue = "") String q, HttpServletRequest request) {
        String query = q.length() > MAX_QUERY ? q.substring(0, MAX_QUERY) : q;
        CatalogService.Suggestions s = catalog.suggest(query, deliveryLocations.pincode(request), LIMIT);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("q", query);
        out.put("medicines", s.products().stream().map(SearchApi::item).toList());
        out.put("categories", s.categories());
        out.put("didYouMean", s.didYouMean());
        return out;
    }

    /**
     * The medicine in a photo. Answers {@code kind} (medicine, prescription or other), what was read ({@code name},
     * {@code genericName}, {@code strength}), the {@code query} to search for (empty when nothing readable), whether
     * the catalogue has it ({@code found}) and its {@code medicines}; or 4xx/503 with a {@code message} to show.
     */
    @PostMapping(value = "/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> photo(@RequestParam("photo") MultipartFile photo, HttpServletRequest request) {
        String type = photo.getContentType() == null ? "" : photo.getContentType().toLowerCase();
        if (photo.isEmpty() || !PHOTO_TYPES.contains(type)) {
            return problem(HttpStatus.BAD_REQUEST, "Please choose a photo (JPEG, PNG or WebP).");
        }
        if (photo.getSize() > MAX_PHOTO) return problem(HttpStatus.PAYLOAD_TOO_LARGE, "That photo is too large. Please try a smaller one.");
        String who = currentUser.find().map(u -> "u:" + u.getId()).orElse("ip:" + request.getRemoteAddr());
        if (!photoThrottle.allow(who)) {
            return problem(HttpStatus.TOO_MANY_REQUESTS, "Too many photo searches. Please wait a minute, or type the name instead.");
        }
        if (!photoReader.isAvailable()) {
            return problem(HttpStatus.SERVICE_UNAVAILABLE, "Search by photo isn't available right now. Please type the medicine's name.");
        }

        MedicinePhotoReader.Reading r;
        try {
            r = photoReader.read(photo.getBytes(), type);
        } catch (GeminiClient.GeminiUnavailableException e) {
            return problem(HttpStatus.SERVICE_UNAVAILABLE, "Search by photo isn't available right now. Please type the medicine's name.");
        } catch (IOException | IllegalStateException e) {
            log.warn("Photo search failed: {}", e.getMessage());
            return problem(HttpStatus.SERVICE_UNAVAILABLE, "Couldn't read that photo. Please try again or type the name.");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", r.kind());
        out.put("name", nz(r.name()));
        out.put("genericName", nz(r.genericName()));
        out.put("strength", nz(r.strength()));
        out.put("confidence", r.confidence());
        String query = "";
        List<Product> found = List.of();
        if (r.isMedicine()) {
            String pincode = deliveryLocations.pincode(request);
            for (String candidate : candidates(r)) {
                List<Product> products = catalog.suggest(candidate, pincode, LIMIT).products();
                if (!products.isEmpty()) { query = candidate; found = products; break; }
            }
            if (query.isEmpty()) query = !nz(r.name()).isBlank() ? nz(r.name()) : nz(r.genericName());
        }
        if (query.length() > MAX_QUERY) query = query.substring(0, MAX_QUERY);
        out.put("query", query.strip());
        out.put("found", !found.isEmpty());
        out.put("medicines", found.stream().map(SearchApi::item).toList());
        return ResponseEntity.ok(out);
    }

    /** What to search for, most specific first: the brand as printed, the brand alone, then the salt and strength. */
    static List<String> candidates(MedicinePhotoReader.Reading r) {
        List<String> out = new ArrayList<>();
        String name = nz(r.name()).strip(), generic = nz(r.genericName()).strip(), strength = nz(r.strength()).strip();
        if (!name.isEmpty()) out.add(name);
        String brand = name.replaceAll("(?i)\\s+\\d[\\d.,/ ]*\\s*(mg|mcg|g|ml|iu|%)?.*$", "").strip();
        if (!brand.isEmpty() && !brand.equalsIgnoreCase(name)) out.add(brand);
        if (!generic.isEmpty() && !strength.isEmpty()) out.add(generic + " " + strength);
        if (!generic.isEmpty()) out.add(generic);
        return out.stream().distinct().toList();
    }

    private static ResponseEntity<Map<String, Object>> problem(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }

    private static Map<String, Object> item(Product p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", p.getName());
        String sub = List.of(nz(p.getGenericName()), nz(p.getPackLabel())).stream()
                .filter(x -> !x.isBlank()).reduce((a, b) -> a + " · " + b).orElse("");
        m.put("sub", sub);
        m.put("category", p.getCategory());
        m.put("url", "medicines/" + IdMask.encode(p.getId(), "medicine"));
        m.put("image", p.getImageUrl() == null || p.getImageUrl().isBlank() ? null : p.getImageUrl().replaceFirst("^/", ""));
        m.put("icon", p.getIcon());
        boolean listed = !p.isUnavailable();
        m.put("price", listed && p.getPrice() != null ? p.getPrice().stripTrailingZeros().toPlainString() : null);
        m.put("mrp", listed && p.getMrp() != null && p.getPrice() != null && p.getMrp().compareTo(p.getPrice()) > 0
                ? p.getMrp().stripTrailingZeros().toPlainString() : null);
        m.put("inStock", listed && p.isInStock());
        m.put("rx", p.isPrescriptionRequired());
        return m;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
