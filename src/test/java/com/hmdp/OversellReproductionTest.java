package com.hmdp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in destructive reproduction: resets only voucher 11. Expects protections disabled. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = "spring.config.location=classpath:oversell-test.yaml")
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfSystemProperty(named = "oversell.repro", matches = "true")
class OversellReproductionTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    private JsonNode post(String path, String cookie, String body, List<String> cookies) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://localhost:8081" + path).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(30000);
        if (cookie != null) connection.setRequestProperty("Cookie", cookie);
        try {
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream out = connection.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            assertEquals(200, connection.getResponseCode(), path);
            if (cookies != null) cookies.add(connection.getHeaderField("Set-Cookie").split(";", 2)[0]);
            try (InputStream input = connection.getInputStream();
                 Scanner scanner = new Scanner(input, "UTF-8").useDelimiter("\\A")) {
                return json.readTree(scanner.hasNext() ? scanner.next() : "{}");
            }
        } finally {
            connection.disconnect();
        }
    }

    @Test
    void reproduceTenConcurrentHttpOrders(CapturedOutput output) throws Exception {
        assertTrue(Boolean.getBoolean("oversell.repro"),
                "Run explicitly with -Doversell.repro=true; deletes orders for voucher 11");
        // Real code endpoint, then extract its six-digit code from the captured backend log.
        List<String> cookies = new ArrayList<>();
        assertTrue(post("/user/code?phone=13686869696", null, null, cookies).path("success").asBoolean());
        Matcher matcher = Pattern.compile("13686869696[^\\r\\n]*?(\\d{6})(?!\\d)").matcher(output.getAll());
        String code = null;
        while (matcher.find()) code = matcher.group(1);
        assertNotNull(code, "Six-digit login code must be present in backend logs");
        String cookie = cookies.get(0);
        assertTrue(post("/user/login", cookie,
                "{\"phone\":\"13686869696\",\"code\":\"" + code + "\"}", null).path("success").asBoolean());

        assertEquals(1, jdbc.update("UPDATE tb_seckill_voucher SET stock=3 WHERE voucher_id=11"));
        jdbc.update("DELETE FROM tb_voucher_order WHERE voucher_id=11");
        assertEquals(Integer.valueOf(3), jdbc.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=11", Integer.class));
        assertEquals(Integer.valueOf(0), jdbc.queryForObject("SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=11", Integer.class));

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CyclicBarrier barrier = new CyclicBarrier(10);
        List<Future<JsonNode>> futures = new ArrayList<>();
        int successes = 0;
        try {
            for (int i = 0; i < 10; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    // LoginInterceptor sets and clears UserHolder in each HTTP server thread.
                    return post("/voucher-order/seckill/11", cookie, null, null);
                }));
            }
            for (Future<JsonNode> future : futures) {
                JsonNode result = future.get(45, TimeUnit.SECONDS);
                System.out.println("OVERSELL_RESPONSE " + result);
                if (result.path("success").asBoolean()) successes++;
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "Workers must terminate");
        }
        Integer stock = jdbc.queryForObject("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=11", Integer.class);
        Integer orders = jdbc.queryForObject("SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=11", Integer.class);
        Integer users = jdbc.queryForObject("SELECT COUNT(DISTINCT user_id) FROM tb_voucher_order WHERE voucher_id=11", Integer.class);
        System.out.printf("OVERSELL_RESULT threads=10 success=%d stock=%d order_count=%d distinct_users=%d%n", successes, stock, orders, users);
        assertEquals(10, successes);
        assertEquals(Integer.valueOf(-7), stock);
        assertEquals(Integer.valueOf(10), orders);
        assertEquals(Integer.valueOf(1), users);
    }
}
