package com.velora.store;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;

@RestController
public class AdminController {
    private static final Set<String> CATEGORIES = Set.of("FURNITURE", "LIGHTING", "OBJECTS", "TEXTILES");
    private static final Set<String> FULFILLMENT_STATES = Set.of("PROCESSING", "SHIPPED", "DELIVERED");
    private final StoreService store;
    private final JavaMailSender mailSender;

    @Value("${velora.admin.token:}") private String adminToken;
    @Value("${spring.mail.username:}") private String senderEmail;

    public AdminController(StoreService store, JavaMailSender mailSender) {
        this.store = store;
        this.mailSender = mailSender;
    }

    @GetMapping("/api/admin/products")
    public List<StoreController.Product> products(HttpServletRequest request) {
        authorize(request);
        return store.adminCatalog();
    }

    @PutMapping(value = "/api/admin/products/{id}", consumes = "application/json")
    public ResponseEntity<Map<String, String>> saveProduct(@PathVariable String id, @RequestBody ProductRequest request, HttpServletRequest servletRequest) {
        authorize(servletRequest);
        if (request == null || !id.equals(request.id()) || !id.matches("[a-z0-9][a-z0-9-]{1,79}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid product ID.");
        if (blankOrTooLong(request.name(), 180) || blankOrTooLong(request.description(), 300) || blankOrTooLong(request.details(), 1200) ||
            blankOrTooLong(request.category(), 40) || request.priceCents() == null || request.priceCents() < 1 || request.priceCents() > 100_000_000 ||
            request.stockQuantity() == null || request.stockQuantity() < 0 || request.stockQuantity() > 100_000 ||
            request.image() == null || request.image().length() > 1000 || !trustedImageUrl(request.image()) ||
            request.badge() != null && request.badge().length() > 60 || request.active() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check the product details and try again.");
        String category = request.category().trim().toUpperCase(Locale.ROOT);
        if (!CATEGORIES.contains(category)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid category.");
        store.saveProduct(new StoreService.ProductInput(id, request.name().trim(), category, request.description().trim(), request.details().trim(), request.priceCents(), request.image().trim(), request.badge() == null ? "" : request.badge().trim(), request.stockQuantity(), request.active()));
        return ResponseEntity.ok(Map.of("message", "Product saved."));
    }

    @GetMapping("/api/admin/orders")
    public List<StoreService.AdminOrder> orders(HttpServletRequest request) {
        authorize(request);
        return store.adminOrders();
    }

    @PatchMapping(value = "/api/admin/orders/{id}/fulfillment", consumes = "application/json")
    public ResponseEntity<Map<String, String>> updateOrder(@PathVariable UUID id, @RequestBody FulfillmentRequest request, HttpServletRequest servletRequest) {
        authorize(servletRequest);
        if (request == null || request.status() == null || !FULFILLMENT_STATES.contains(request.status()) || request.trackingNumber() != null && request.trackingNumber().length() > 160)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check the fulfillment details and try again.");
        String status = request.status();
        String tracking = request.trackingNumber() == null ? null : request.trackingNumber().trim();
        if (!store.updateFulfillment(id, status, tracking)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Order not found, unpaid, or fulfillment transition is invalid.");
        if ("SHIPPED".equals(status) && senderEmail != null && !senderEmail.isBlank()) store.sendShippingNotice(id, tracking, senderEmail, mailSender);
        return ResponseEntity.ok(Map.of("message", "Fulfillment status updated."));
    }

    private void authorize(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        String supplied = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : "";
        if (adminToken == null || adminToken.length() < 32 || supplied.length() > 512 ||
            !MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Admin access is not configured or authorized.");
    }

    private static boolean blankOrTooLong(String value, int maxLength) { return value == null || value.isBlank() || value.length() > maxLength; }

    private static boolean trustedImageUrl(String value) {
        try { URI uri = URI.create(value.trim()); return "https".equalsIgnoreCase(uri.getScheme()) && "images.unsplash.com".equalsIgnoreCase(uri.getHost()); }
        catch (Exception e) { return false; }
    }

    public record ProductRequest(String id, String name, String category, String description, String details, Long priceCents, String image, String badge, Integer stockQuantity, Boolean active) {}
    public record FulfillmentRequest(String status, String trackingNumber) {}
}
