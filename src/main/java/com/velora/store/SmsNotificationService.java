package com.velora.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

@Service
public class SmsNotificationService {
    private static final Logger log = LoggerFactory.getLogger(SmsNotificationService.class);
    private final HttpClient http = HttpClient.newBuilder().build();

    @Value("${velora.sms.twilio.account-sid:}") private String accountSid;
    @Value("${velora.sms.twilio.auth-token:}") private String authToken;
    @Value("${velora.sms.twilio.from-number:}") private String fromNumber;
    @Value("${velora.orders.phone:}") private String ordersPhone;

    public void notifyPaidOrder(StoreService.OrderReceipt order, String amount) {
        if (!configured()) {
            log.warn("SMS notifications skipped: configure TWILIO_ACCOUNT_SID, TWILIO_AUTH_TOKEN, TWILIO_FROM_NUMBER, and ORDERS_PHONE.");
            return;
        }
        String orderRef = order.id().toString().substring(0, 8).toUpperCase();
        send(ordersPhone, "VELORA order " + orderRef + " paid: " + amount + ". Customer: " + order.customerName() + " (" + order.customerPhone() + ").");
        if (order.customerSmsOptIn()) {
            if (order.customerPhone() == null || order.customerPhone().isBlank()) {
                log.warn("Customer SMS skipped for order {}: Stripe did not return a phone number.", order.id());
            } else {
                send(order.customerPhone(), "VELORA: your order " + orderRef + " is confirmed. Total: " + amount + ". Thank you for your order!");
            }
        }
    }

    public boolean configured() {
        return accountSid != null && !accountSid.isBlank() && authToken != null && !authToken.isBlank() &&
            fromNumber != null && !fromNumber.isBlank() && ordersPhone != null && !ordersPhone.isBlank();
    }

    private void send(String to, String message) {
        try {
            String form = "To=" + encode(to) + "&From=" + encode(fromNumber) + "&Body=" + encode(message);
            String credentials = Base64.getEncoder().encodeToString((accountSid + ":" + authToken).getBytes(StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.twilio.com/2010-04-01/Accounts/" + accountSid + "/Messages.json"))
                .header("Authorization", "Basic " + credentials)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(java.time.Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.error("Twilio SMS request failed with HTTP {}.", response.statusCode());
                throw new IllegalStateException("Twilio SMS request failed with HTTP " + response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SMS request was interrupted.", e);
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) throw state;
            log.error("Could not send SMS: {}", e.toString());
            throw new IllegalStateException("Could not send SMS notification.", e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
