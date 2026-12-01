package com.velora.store;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Duration;
import java.util.*;

@RestController
public class StoreController {
    private static final Logger log = LoggerFactory.getLogger(StoreController.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JavaMailSender mailSender;
    private final StoreService store;
    private final SmsNotificationService smsNotifications;

    @Value("${velora.stripe.secret-key:}") private String stripeSecret;
    @Value("${velora.stripe.webhook-secret:}") private String webhookSecret;
    @Value("${velora.stripe.shipping-rate-id:}") private String stripeShippingRateId;
    @Value("${velora.stripe.automatic-tax:false}") private boolean automaticTax;
    @Value("${velora.store.url:http://localhost:8080}") private String storeUrl;
    @Value("${velora.orders.email:}") private String ordersEmail;
    @Value("${spring.mail.username:}") private String senderEmail;

    public StoreController(JavaMailSender mailSender, StoreService store, SmsNotificationService smsNotifications) {
        this.mailSender = mailSender;
        this.store = store;
        this.smsNotifications = smsNotifications;
    }

    @GetMapping("/api/products")
    public List<Product> products() { return store.catalog(); }

    @PostMapping(value = "/api/newsletter", consumes = "application/json")
    public ResponseEntity<Map<String, String>> newsletter(@RequestBody NewsletterRequest request) {
        if (request == null || !validEmail(request.email()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid email address.");
        if (ordersEmail.isBlank() || senderEmail.isBlank()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Email signup is being set up.");
        boolean added = store.saveNewsletterSignup(request.email().trim().toLowerCase(Locale.ROOT));
        if (added) {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(senderEmail); message.setTo(ordersEmail); message.setSubject("VELORA newsletter signup");
            message.setText("New newsletter signup: " + request.email().trim()); mailSender.send(message);
            store.markNewsletterNotified(request.email().trim().toLowerCase(Locale.ROOT));
        }
        return ResponseEntity.ok(Map.of("message", "You're on the list."));
    }

    @PostMapping(value = "/api/checkout", consumes = "application/json")
    public ResponseEntity<Map<String, String>> checkout(@RequestBody CheckoutRequest request) {
        if (stripeSecret.isBlank()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("message", "Checkout is not configured. Set STRIPE_SECRET_KEY in the backend environment."));
        if (ordersEmail.isBlank() || senderEmail.isBlank()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("message", "Checkout needs order email settings. Configure ORDERS_EMAIL, SMTP_HOST, SMTP_USERNAME, and SMTP_PASSWORD."));
        if (request == null || request.items() == null || request.items().isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your bag is empty.");
        if (request.items().size() > 20) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A checkout can contain at most 20 different products.");
        if (request.email() != null && !request.email().isBlank() && !validEmail(request.email()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid email address.");
        StoreService.PendingOrder order = store.createPendingOrder(request.items(), request.email() == null ? null : request.email().trim());
        try {
            StringBuilder body = new StringBuilder();
            int index = 0;
            for (StoreService.OrderLine item : order.lines()) {
                add(body, "line_items[" + index + "][price_data][currency]", "usd");
                add(body, "line_items[" + index + "][price_data][unit_amount]", Long.toString(item.unitPriceCents()));
                if (automaticTax) add(body, "line_items[" + index + "][price_data][tax_behavior]", "exclusive");
                add(body, "line_items[" + index + "][price_data][product_data][name]", item.name());
                add(body, "line_items[" + index + "][quantity]", Integer.toString(item.quantity()));
                index++;
            }
            add(body, "mode", "payment");
            add(body, "success_url", storeUrl + "/?order=success&session_id={CHECKOUT_SESSION_ID}");
            add(body, "cancel_url", storeUrl + "/?order=cancelled");
            add(body, "billing_address_collection", "required");
            if (automaticTax) add(body, "automatic_tax[enabled]", "true");
            if (!stripeShippingRateId.isBlank()) add(body, "shipping_options[0][shipping_rate]", stripeShippingRateId);
            String[] shippingCountries = {"US","CA","GB","AU","PK","AE","AF","AL","AM","AR","AT","AZ","BA","BD","BE","BG","BH","BN","BO","BR","BS","BT","BW","BY","CH","CL","CN","CO","CR","CY","CZ","DE","DK","DO","DZ","EC","EE","EG","ES","ET","FI","FJ","FR","GE","GH","GR","GT","HK","HN","HR","HU","ID","IE","IL","IN","IQ","IS","IT","JM","JO","JP","KE","KG","KH","KR","KW","KZ","LA","LB","LK","LT","LU","LV","MA","MD","ME","MG","MK","MM","MN","MO","MT","MU","MV","MX","MY","NG","NI","NL","NO","NP","NZ","OM","PA","PE","PH","PL","PT","PY","QA","RO","RS","RU","SA","SE","SG","SI","SK","SN","TH","TJ","TM","TN","TR","TW","TZ","UA","UG","UY","UZ","VN","ZA","ZM","ZW"};
            for (int i = 0; i < shippingCountries.length; i++) add(body, "shipping_address_collection[allowed_countries][" + i + "]", shippingCountries[i]);
            add(body, "phone_number_collection[enabled]", "true");
            add(body, "customer_creation", "always");
            add(body, "metadata[velora_order_id]", order.id().toString());
            add(body, "metadata[customer_sms_opt_in]", Boolean.toString(request.smsOptIn()));
            add(body, "client_reference_id", order.id().toString());
            // Leave margin above Stripe's 30-minute minimum so request latency cannot
            // make the session expiry invalid by the time Stripe processes it.
            add(body, "expires_at", Long.toString(Instant.now().getEpochSecond() + 3600));
            if (request.email() != null && !request.email().isBlank()) add(body, "customer_email", request.email().trim());
            HttpRequest stripeRequest = HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/checkout/sessions"))
                .header("Authorization", "Bearer " + stripeSecret).header("Content-Type", "application/x-www-form-urlencoded").header("Idempotency-Key", order.id().toString())
                .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            HttpResponse<String> response = http.send(stripeRequest, HttpResponse.BodyHandlers.ofString());
            JsonNode json = mapper.readTree(response.body());
            if (response.statusCode() >= 300) {
                JsonNode stripeError = json.path("error");
                String errorType = stripeError.path("type").asString("unknown");
                String errorCode = stripeError.path("code").asString("unknown");
                String errorParam = stripeError.path("param").asString("unknown");
                String stripeMessage = stripeError.path("message").asString("No error message returned");
                log.warn("Stripe Checkout rejected the request: status={}, type={}, code={}, param={}, message={}",
                    response.statusCode(), errorType, errorCode, errorParam, stripeMessage);
                store.failCheckout(order.id());
                String detail = "Stripe couldn't start checkout: " + stripeMessage;
                if (!"unknown".equals(errorParam)) detail += " (parameter: " + errorParam + ")";
                if (!"unknown".equals(errorCode)) detail += " [" + errorCode + "]";
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("message", detail));
            }
            String checkoutUrl = json.path("url").asString();
            String sessionId = json.path("id").asString();
            if (checkoutUrl.isBlank() || sessionId.isBlank()) throw new IllegalStateException("Stripe returned an incomplete checkout session.");
            store.attachCheckoutSession(order.id(), sessionId);
            return ResponseEntity.ok(Map.of("url", checkoutUrl));
        } catch (ResponseStatusException e) { store.failCheckout(order.id()); throw e; }
        catch (Exception e) {
            store.failCheckout(order.id());
            log.warn("Could not create Stripe Checkout Session: {}", e.toString());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("message", "Could not connect to Stripe. Check the backend log and try again."));
        }
    }

    @PostMapping("/api/stripe/webhook")
    public ResponseEntity<String> stripeWebhook(@RequestBody String payload, @RequestHeader(value = "Stripe-Signature", required = false) String signature) {
        if (webhookSecret.isBlank() || !validSignature(payload, signature)) return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("Invalid signature");
        try {
            JsonNode event = mapper.readTree(payload);
            String eventType = event.path("type").asString();
            JsonNode session = event.path("data").path("object");
            if ("checkout.session.completed".equals(eventType) || "checkout.session.async_payment_succeeded".equals(eventType)) {
                if ("paid".equals(session.path("payment_status").asString())) {
                    StoreService.OrderReceipt receipt = store.recordPaidOrder(event, session);
                    if (receipt != null) {
                        notifyStore(receipt);
                        store.markNotificationSent(receipt.id());
                    }
                }
            } else if ("checkout.session.expired".equals(eventType)) {
                store.releasePendingOrder(event, session.path("id").asString(), "EXPIRED");
            } else if ("checkout.session.async_payment_failed".equals(eventType)) {
                store.releasePendingOrder(event, session.path("id").asString(), "FAILED");
            }
            return ResponseEntity.ok("ok");
        } catch (Exception e) {
            log.error("Stripe webhook processing failed.", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Processing failed; retry the event.");
        }
    }

    private boolean validSignature(String payload, String header) {
        if (header == null) return false;
        try {
            String timestamp = Arrays.stream(header.split(",")).filter(s -> s.startsWith("t=")).map(s -> s.substring(2)).findFirst().orElse("");
            String v1 = Arrays.stream(header.split(",")).filter(s -> s.startsWith("v1=")).map(s -> s.substring(3)).findFirst().orElse("");
            if (timestamp.isBlank() || v1.isBlank() || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) return false;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8)));
            return java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), v1.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) { return false; }
    }

    private void notifyStore(StoreService.OrderReceipt order) {
        if (ordersEmail.isBlank() || senderEmail.isBlank()) throw new IllegalStateException("Order notification email is not configured.");
        String amount = String.format(Locale.US, "%.2f %s", order.totalCents() / 100.0, order.currency());
        StringBuilder lines = new StringBuilder();
        for (StoreService.OrderLine item : order.lines()) lines.append("- ").append(item.name()).append(" x ").append(item.quantity()).append(" @ ").append(String.format(Locale.US, "%.2f %s", item.unitPriceCents() / 100.0, order.currency())).append("\n");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(senderEmail); message.setTo(ordersEmail); message.setSubject("New VELORA order · " + order.id());
        message.setText("A payment has completed on VELORA.\n\nOrder: " + order.id() + "\nItems:\n" + lines + "\nCustomer: " + order.customerName() + "\nEmail: " + order.customerEmail() + "\nPhone: " + order.customerPhone() + "\nShip to: " + order.shippingAddress() + "\nTotal: " + amount);
        mailSender.send(message);
        if (validEmail(order.customerEmail())) {
            SimpleMailMessage confirmation = new SimpleMailMessage();
            confirmation.setFrom(senderEmail); confirmation.setTo(order.customerEmail()); confirmation.setSubject("Your VELORA order is confirmed · " + order.id());
            confirmation.setText("Thank you for your order. Your payment is confirmed.\n\nOrder: " + order.id() + "\nItems:\n" + lines + "\nShip to: " + order.shippingAddress() + "\nTotal: " + amount + "\n\nWe will send another note when your order ships.");
            mailSender.send(confirmation);
        }
        smsNotifications.notifyPaidOrder(order, amount);
    }

    private static void add(StringBuilder body, String key, String value) {
        if (!body.isEmpty()) body.append('&');
        body.append(URLEncoder.encode(key, StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    private static boolean validEmail(String email) {
        return email != null && email.length() <= 254 && email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    }

    public record Product(String id, String name, String category, String description, String details, long priceCents, String currency, String image, String badge, int stockQuantity, boolean active) {}
    public record CartItem(String id, int quantity) {}
    public record CheckoutRequest(List<CartItem> items, String email, boolean smsOptIn) {}
    public record NewsletterRequest(String email) {}
}
