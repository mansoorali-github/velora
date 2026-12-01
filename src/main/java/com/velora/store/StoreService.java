package com.velora.store;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class StoreService {
    private static final RowMapper<StoreController.Product> PRODUCT_MAPPER = StoreService::mapProduct;
    private final JdbcTemplate jdbc;

    public StoreService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<StoreController.Product> catalog() {
        return jdbc.query("SELECT id,name,category,description,details,price_cents,currency,image_url,badge,stock_quantity,is_active FROM products WHERE is_active=TRUE ORDER BY created_at,id", PRODUCT_MAPPER);
    }

    public List<StoreController.Product> adminCatalog() {
        return jdbc.query("SELECT id,name,category,description,details,price_cents,currency,image_url,badge,stock_quantity,is_active FROM products ORDER BY created_at,id", PRODUCT_MAPPER);
    }

    @Transactional
    public void saveProduct(ProductInput product) {
        int updated = jdbc.update("UPDATE products SET name=?,category=?,description=?,details=?,price_cents=?,currency='USD',image_url=?,badge=?,stock_quantity=?,is_active=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
            product.name(), product.category(), product.description(), product.details(), product.priceCents(), product.image(), product.badge(), product.stockQuantity(), product.active(), product.id());
        if (updated == 0) jdbc.update("INSERT INTO products (id,name,category,description,details,price_cents,currency,image_url,badge,stock_quantity,is_active) VALUES (?,?,?,?,?,?,'USD',?,?,?,?)",
            product.id(), product.name(), product.category(), product.description(), product.details(), product.priceCents(), product.image(), product.badge(), product.stockQuantity(), product.active());
    }

    public List<AdminOrder> adminOrders() {
        List<AdminOrder> orders = jdbc.query("SELECT id,status,fulfillment_status,tracking_number,customer_email,customer_name,customer_phone,shipping_line1,shipping_line2,shipping_city,shipping_region,shipping_postal_code,shipping_country,total_cents,currency,created_at FROM orders ORDER BY created_at DESC LIMIT 200",
            (rs, row) -> new AdminOrder(UUID.fromString(rs.getString("id")), rs.getString("status"), rs.getString("fulfillment_status"), rs.getString("tracking_number"), rs.getString("customer_email"), rs.getString("customer_name"), rs.getString("customer_phone"),
                String.join(", ", blank(rs.getString("shipping_line1")), blank(rs.getString("shipping_line2")), blank(rs.getString("shipping_city")), blank(rs.getString("shipping_region")), blank(rs.getString("shipping_postal_code")), blank(rs.getString("shipping_country"))),
                rs.getLong("total_cents"), rs.getString("currency").trim(), rs.getTimestamp("created_at").toInstant().toString(), List.of()));
        List<AdminOrder> complete = new ArrayList<>();
        for (AdminOrder order : orders) {
            List<OrderLine> lines = jdbc.query("SELECT product_id,product_name,unit_price_cents,quantity FROM order_items WHERE order_id=? ORDER BY id",
                (rs, row) -> new OrderLine(rs.getString("product_id"), rs.getString("product_name"), rs.getLong("unit_price_cents"), rs.getInt("quantity")), order.id());
            complete.add(new AdminOrder(order.id(), order.paymentStatus(), order.fulfillmentStatus(), order.trackingNumber(), order.customerEmail(), order.customerName(), order.customerPhone(), order.shippingAddress(), order.totalCents(), order.currency(), order.createdAt(), lines));
        }
        return complete;
    }

    public boolean updateFulfillment(UUID orderId, String status, String trackingNumber) {
        String previousStatuses = switch (status) {
            case "PROCESSING" -> "'UNFULFILLED','PROCESSING'";
            case "SHIPPED" -> "'PROCESSING','SHIPPED'";
            case "DELIVERED" -> "'SHIPPED','DELIVERED'";
            default -> "''";
        };
        return jdbc.update("UPDATE orders SET fulfillment_status=?,tracking_number=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PAID' AND fulfillment_status IN (" + previousStatuses + ")", status, trackingNumber, orderId) == 1;
    }

    public void sendShippingNotice(UUID orderId, String trackingNumber, String senderEmail, JavaMailSender mailSender) {
        List<String> emails = jdbc.query("SELECT customer_email FROM orders WHERE id=? AND status='PAID' AND fulfillment_status='SHIPPED'", (rs, row) -> rs.getString(1), orderId);
        if (emails.isEmpty() || emails.getFirst() == null || emails.getFirst().isBlank()) return;
        SimpleMailMessage notice = new SimpleMailMessage();
        notice.setFrom(senderEmail);
        notice.setTo(emails.getFirst());
        notice.setSubject("Your VELORA order has shipped · " + orderId);
        notice.setText("Your VELORA order " + orderId + " is on its way." + (trackingNumber == null || trackingNumber.isBlank() ? "" : "\nTracking number: " + trackingNumber));
        mailSender.send(notice);
    }

    @Transactional
    public PendingOrder createPendingOrder(List<StoreController.CartItem> requestedItems, String email) {
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (StoreController.CartItem item : requestedItems) {
            if (item == null || item.id() == null || item.quantity() < 1 || item.quantity() > 10)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check the products and quantities in your bag.");
            int combined = quantities.getOrDefault(item.id(), 0) + item.quantity();
            if (combined > 10) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A product quantity cannot exceed 10.");
            quantities.put(item.id(), combined);
        }

        UUID orderId = UUID.randomUUID();
        long total = 0;
        List<OrderLine> lines = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : quantities.entrySet()) {
            StoreController.Product product = findActiveProduct(entry.getKey());
            int quantity = entry.getValue();
            int reserved = jdbc.update("UPDATE products SET stock_quantity=stock_quantity-?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND is_active=TRUE AND stock_quantity>=?", quantity, product.id(), quantity);
            if (reserved != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, product.name() + " is no longer available in that quantity.");
            total = Math.addExact(total, Math.multiplyExact(product.priceCents(), quantity));
            lines.add(new OrderLine(product.id(), product.name(), product.priceCents(), quantity));
        }

        jdbc.update("INSERT INTO orders (id,status,customer_email,subtotal_cents,total_cents,currency) VALUES (?, 'CREATING', ?, ?, ?, 'USD')", orderId, email, total, total);
        for (OrderLine line : lines) jdbc.update("INSERT INTO order_items (order_id,product_id,product_name,unit_price_cents,quantity) VALUES (?,?,?,?,?)", orderId, line.productId(), line.name(), line.unitPriceCents(), line.quantity());
        return new PendingOrder(orderId, total, lines);
    }

    @Transactional
    public void attachCheckoutSession(UUID orderId, String sessionId) {
        int updated = jdbc.update("UPDATE orders SET stripe_session_id=?,status='PENDING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='CREATING'", sessionId, orderId);
        if (updated != 1) throw new IllegalStateException("Could not attach Stripe checkout session to order.");
    }

    @Transactional
    public void failCheckout(UUID orderId) {
        List<String> status = jdbc.query("SELECT status FROM orders WHERE id=? FOR UPDATE", (rs, row) -> rs.getString(1), orderId);
        if (status.isEmpty() || !"CREATING".equals(status.getFirst())) return;
        restoreStock(orderId);
        jdbc.update("UPDATE orders SET status='FAILED',updated_at=CURRENT_TIMESTAMP WHERE id=?", orderId);
    }

    @Transactional
    public OrderReceipt recordPaidOrder(JsonNode event, JsonNode session) {
        String eventId = event.path("id").asString();
        String eventType = event.path("type").asString("checkout.session.completed");
        String sessionId = session.path("id").asString();
        List<OrderState> result = jdbc.query("SELECT id,status,total_cents,notification_sent_at FROM orders WHERE stripe_session_id=? FOR UPDATE", (rs, row) -> new OrderState(UUID.fromString(rs.getString("id")), rs.getString("status"), rs.getLong("total_cents"), rs.getObject("notification_sent_at") != null), sessionId);
        if (result.isEmpty()) throw new IllegalStateException("Paid checkout has no matching VELORA order.");
        OrderState order = result.getFirst();
        long paidCents = session.path("amount_total").asLong(-1);
        if (paidCents < order.totalCents()) throw new IllegalStateException("Stripe total is below the stored order subtotal.");
        String eventExists = jdbc.query("SELECT event_id FROM stripe_events WHERE event_id=?", (rs, row) -> rs.getString(1), eventId).stream().findFirst().orElse(null);
        if (eventExists == null) {
            JsonNode customer = session.path("customer_details");
            JsonNode billing = customer.path("address");
            JsonNode shipping = session.path("shipping_details");
            JsonNode shippingAddress = shipping.path("address");
            String currency = session.path("currency").asString("usd").toUpperCase();
            jdbc.update("UPDATE orders SET status='PAID',customer_email=?,customer_name=?,customer_phone=?,customer_sms_opt_in=?,billing_line1=?,billing_line2=?,billing_city=?,billing_region=?,billing_postal_code=?,billing_country=?,shipping_name=?,shipping_phone=?,shipping_line1=?,shipping_line2=?,shipping_city=?,shipping_region=?,shipping_postal_code=?,shipping_country=?,total_cents=?,currency=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                customer.path("email").asString(null), customer.path("name").asString(null), customer.path("phone").asString(null),
                session.path("metadata").path("customer_sms_opt_in").asBoolean(false),
                textOrNull(billing,"line1"), textOrNull(billing,"line2"), textOrNull(billing,"city"), textOrNull(billing,"state"), textOrNull(billing,"postal_code"), textOrNull(billing,"country"),
                textOrNull(shipping,"name"), textOrNull(shipping,"phone"), textOrNull(shippingAddress,"line1"), textOrNull(shippingAddress,"line2"), textOrNull(shippingAddress,"city"), textOrNull(shippingAddress,"state"), textOrNull(shippingAddress,"postal_code"), textOrNull(shippingAddress,"country"), paidCents, currency, order.id());
            jdbc.update("INSERT INTO stripe_events (event_id,event_type) VALUES (?,?)", eventId, eventType);
        }
        if (order.notificationSent()) return null;
        return receipt(order.id(), session);
    }

    @Transactional
    public void markNotificationSent(UUID orderId) {
        jdbc.update("UPDATE orders SET notification_sent_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PAID' AND notification_sent_at IS NULL", orderId);
    }

    @Transactional
    public void releasePendingOrder(JsonNode event, String sessionId, String terminalStatus) {
        String eventId = event.path("id").asString();
        List<OrderState> result = jdbc.query("SELECT id,status,total_cents,notification_sent_at FROM orders WHERE stripe_session_id=? FOR UPDATE", (rs, row) -> new OrderState(UUID.fromString(rs.getString("id")), rs.getString("status"), rs.getLong("total_cents"), rs.getObject("notification_sent_at") != null), sessionId);
        if (result.isEmpty()) return;
        OrderState order = result.getFirst();
        List<String> known = jdbc.query("SELECT event_id FROM stripe_events WHERE event_id=?", (rs, row) -> rs.getString(1), eventId);
        if (known.isEmpty()) {
            if ("PENDING".equals(order.status())) {
                restoreStock(order.id());
                jdbc.update("UPDATE orders SET status=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", terminalStatus, order.id());
            }
            jdbc.update("INSERT INTO stripe_events (event_id,event_type) VALUES (?,?)", eventId, event.path("type").asString("checkout.session.expired"));
        }
    }

    public boolean saveNewsletterSignup(String email) {
        try { jdbc.update("INSERT INTO newsletter_subscribers (email) VALUES (?)", email); return true; }
        catch (DuplicateKeyException ignored) {
            return !jdbc.query("SELECT email FROM newsletter_subscribers WHERE email=? AND owner_notified_at IS NULL", (rs, row) -> rs.getString(1), email).isEmpty();
        }
    }

    public void markNewsletterNotified(String email) {
        jdbc.update("UPDATE newsletter_subscribers SET owner_notified_at=CURRENT_TIMESTAMP WHERE email=? AND owner_notified_at IS NULL", email);
    }

    private StoreController.Product findActiveProduct(String id) {
        List<StoreController.Product> products = jdbc.query("SELECT id,name,category,description,details,price_cents,currency,image_url,badge,stock_quantity,is_active FROM products WHERE id=? AND is_active=TRUE", PRODUCT_MAPPER, id);
        if (products.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A product in your bag is unavailable.");
        return products.getFirst();
    }

    private void restoreStock(UUID orderId) {
        jdbc.update("UPDATE products SET stock_quantity=stock_quantity+(SELECT quantity FROM order_items WHERE order_id=? AND product_id=products.id),updated_at=CURRENT_TIMESTAMP WHERE id IN (SELECT product_id FROM order_items WHERE order_id=?)", orderId, orderId);
    }

    private OrderReceipt receipt(UUID orderId, JsonNode session) {
        List<OrderLine> lines = jdbc.query("SELECT product_id,product_name,unit_price_cents,quantity FROM order_items WHERE order_id=? ORDER BY id", (rs, row) -> new OrderLine(rs.getString("product_id"), rs.getString("product_name"), rs.getLong("unit_price_cents"), rs.getInt("quantity")), orderId);
        JsonNode customer = session.path("customer_details");
        JsonNode shipping = session.path("shipping_details");
        JsonNode address = shipping.path("address");
        if (address.isMissingNode() || address.isNull()) address = customer.path("address");
        String customerName = shipping.path("name").asString(customer.path("name").asString("Customer"));
        String phone = shipping.path("phone").asString(customer.path("phone").asString("Not provided"));
        String shipTo = String.join(", ", value(address,"line1"), value(address,"line2"), value(address,"city"), value(address,"state"), value(address,"postal_code"), value(address,"country"));
        boolean customerSmsOptIn = jdbc.queryForObject("SELECT customer_sms_opt_in FROM orders WHERE id=?", Boolean.class, orderId);
        return new OrderReceipt(orderId, customerName, customer.path("email").asString("Not provided"), phone, shipTo, session.path("amount_total").asLong(), session.path("currency").asString("USD").toUpperCase(), lines, customerSmsOptIn);
    }

    private static StoreController.Product mapProduct(ResultSet rs, int row) throws SQLException {
        return new StoreController.Product(rs.getString("id"), rs.getString("name"), rs.getString("category"), rs.getString("description"), rs.getString("details"), rs.getLong("price_cents"), rs.getString("currency").trim(), rs.getString("image_url"), rs.getString("badge"), rs.getInt("stock_quantity"), rs.getBoolean("is_active"));
    }

    private static String textOrNull(JsonNode node, String field) {
        return node.path(field).isMissingNode() || node.path(field).isNull() ? null : node.path(field).asString(null);
    }

    private static String value(JsonNode node, String field) {
        return textOrNull(node, field) == null ? "" : textOrNull(node, field);
    }

    private static String blank(String value) { return value == null ? "" : value; }

    private record OrderState(UUID id, String status, long totalCents, boolean notificationSent) {}
    public record PendingOrder(UUID id, long totalCents, List<OrderLine> lines) {}
    public record OrderLine(String productId, String name, long unitPriceCents, int quantity) {}
    public record OrderReceipt(UUID id, String customerName, String customerEmail, String customerPhone, String shippingAddress, long totalCents, String currency, List<OrderLine> lines, boolean customerSmsOptIn) {}
    public record ProductInput(String id, String name, String category, String description, String details, long priceCents, String image, String badge, int stockQuantity, boolean active) {}
    public record AdminOrder(UUID id, String paymentStatus, String fulfillmentStatus, String trackingNumber, String customerEmail, String customerName, String customerPhone, String shippingAddress, long totalCents, String currency, String createdAt, List<OrderLine> lines) {}
}
