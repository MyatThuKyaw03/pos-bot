package com.brlrlr.posbot.order.service;

import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.entity.OrderItem;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.repository.ProductRepository;
import com.brlrlr.posbot.pos.service.MerchantService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.NumberFormat;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Renders a clean 800px-wide business receipt ("Order Slip") PNG for an order
 * using pure
 * {@link BufferedImage} / {@link Graphics2D}, stores it under
 * {@code {base-dir}/{tenantId}/{orderNumber}.png} and records the path
 * (relative to the base dir)
 * in {@code orders.slip_image_path}.
 */
@Slf4j
@Service
public class OrderSlipImageService {

    static {
        // Never require a display server for receipt rendering
        System.setProperty("java.awt.headless", "true");
    }

    static final int SLIP_WIDTH = 800;
    private static final int MARGIN = 40;
    private static final int CONTENT_WIDTH = SLIP_WIDTH - 2 * MARGIN;

    private static final Color CREAM = new Color(0xFA, 0xF9, 0xF5);
    private static final Color CHARCOAL = new Color(0x1C, 0x1C, 0x1E);
    private static final Color BORDER = new Color(0xE5, 0xE4, 0xDE);
    private static final Color MUTED = new Color(0x6B, 0x6B, 0x70);
    private static final Color WHITE = Color.WHITE;

    /**
     * Myanmar-capable families first, then the logical SansSerif composite font as
     * last resort.
     */
    private static final List<String> FONT_CANDIDATES = List.of(
            "Noto Sans Myanmar", "Noto Serif Myanmar", "Padauk", "Myanmar Text", "Pyidaungsu",
            "Myanmar3", "Parabaik", "Noto Sans", "DejaVu Sans", Font.SANS_SERIF);

    private static final DateTimeFormatter SLIP_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final MerchantService merchantService;
    private final Path baseDir;

    private volatile Set<String> installedFamilies;

    public OrderSlipImageService(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            MerchantService merchantService,
            @Value("${app.storage.base-dir:./data/slips}") String baseDir) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.merchantService = merchantService;
        this.baseDir = Path.of(baseDir).toAbsolutePath().normalize();
    }

    // ------------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------------

    /**
     * Always (re)renders the slip so it reflects the order's current status, and
     * persists the path.
     */
    @Transactional
    public Path generateAndStoreSlip(UUID tenantId, UUID orderId) {
        Order order = loadOrder(tenantId, orderId);
        return renderAndStore(order);
    }

    /**
     * Same as {@link #generateAndStoreSlip} but never throws: image rendering is a
     * side effect that must not
     * break order placement, confirmation or cancellation (e.g. on hosts with no
     * fonts installed).
     */
    @Transactional
    public Optional<Path> tryGenerateAndStoreSlip(UUID tenantId, UUID orderId) {
        try {
            return Optional.of(generateAndStoreSlip(tenantId, orderId));
        } catch (Exception | LinkageError | InternalError ex) {
            log.warn("Order slip generation failed for order {} (tenant {}): {}", orderId, tenantId, ex.toString());
            return Optional.empty();
        }
    }

    /**
     * Returns the stored slip, generating it on the fly if it has never been
     * created or the file is gone.
     */
    @Transactional
    public Path getOrGenerateSlip(UUID tenantId, UUID orderId) {
        Order order = loadOrder(tenantId, orderId);
        Optional<Path> existing = resolveStoredPath(order);
        if (existing.isPresent()) {
            return existing.get();
        }
        return renderAndStore(order);
    }

    @Transactional
    public byte[] getSlipPngBytes(UUID tenantId, UUID orderId) {
        Path path = getOrGenerateSlip(tenantId, orderId);
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read order slip image: " + path, e);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Persistence helpers
    // ------------------------------------------------------------------------------------------

    private Order loadOrder(UUID tenantId, UUID orderId) {
        return orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        String.format("Order %s not found for tenant %s", orderId, tenantId)));
    }

    private Optional<Path> resolveStoredPath(Order order) {
        String rel = order.getSlipImagePath();
        if (rel == null || rel.isBlank()) {
            return Optional.empty();
        }
        Path resolved = baseDir.resolve(rel).normalize();
        if (resolved.startsWith(baseDir) && Files.isRegularFile(resolved)) {
            return Optional.of(resolved);
        }
        return Optional.empty();
    }

    private Path renderAndStore(Order order) {
        Merchant merchant = merchantService.getMerchantEntity(order.getTenantId());
        BufferedImage image = render(order, merchant);

        String safeOrderNumber = order.getOrderNumber().replaceAll("[^A-Za-z0-9._-]", "_");
        String relativePath = order.getTenantId() + "/" + safeOrderNumber + ".png";
        Path target = baseDir.resolve(relativePath).normalize();
        if (!target.startsWith(baseDir)) {
            throw new IllegalStateException("Resolved slip path escapes storage base directory");
        }

        try {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), safeOrderNumber + "-", ".png.tmp");
            try {
                if (!ImageIO.write(image, "png", tmp.toFile())) {
                    throw new IllegalStateException("No PNG ImageWriter available");
                }
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write order slip image: " + target, e);
        }

        order.setSlipImagePath(relativePath);
        orderRepository.save(order);
        log.info("Order slip generated: tenantId={}, orderNumber={}, path={}",
                order.getTenantId(), order.getOrderNumber(), relativePath);
        return target;
    }

    // ------------------------------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------------------------------

    private BufferedImage render(Order order, Merchant merchant) {
        SlipData data = buildSlipData(order, merchant);

        // Pass 1: measure total height on a tall scratch canvas. Pass 2: draw on an
        // exactly-sized image.
        BufferedImage scratch = new BufferedImage(SLIP_WIDTH, 6000, BufferedImage.TYPE_INT_RGB);
        Graphics2D sg = prepare(scratch);
        int height;
        try {
            height = draw(sg, data) + MARGIN;
        } finally {
            sg.dispose();
        }

        BufferedImage image = new BufferedImage(SLIP_WIDTH, Math.max(height, 400), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = prepare(image);
        try {
            draw(g, data);
        } finally {
            g.dispose();
        }
        return image;
    }

    private Graphics2D prepare(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(CREAM);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        return g;
    }

    /** Draws the slip and returns the y coordinate just below the last element. */
    private int draw(Graphics2D g, SlipData d) {
        // ---- Header band
        // -------------------------------------------------------------------
        int headerHeight = 124;
        g.setColor(CHARCOAL);
        g.fillRect(0, 0, SLIP_WIDTH, headerHeight);

        String badgeText = d.statusLabel;
        Font badgeFont = fontFor(badgeText, Font.BOLD, 14f);
        int badgeW = g.getFontMetrics(badgeFont).stringWidth(badgeText) + 28;
        int badgeH = 30;
        int badgeX = SLIP_WIDTH - MARGIN - badgeW;

        int nameMaxWidth = badgeX - MARGIN - 16;
        Font merchantFont = fontFor(d.merchantName, Font.BOLD, 30f);
        text(g, fit(d.merchantName, g.getFontMetrics(merchantFont), nameMaxWidth), MARGIN, 62, merchantFont, CREAM);
        text(g, "ORDER SLIP", MARGIN, 94, fontFor("ORDER SLIP", Font.PLAIN, 14f), new Color(0xA1, 0xA1, 0xAA));

        g.setColor(d.statusBg);
        g.fillRoundRect(badgeX, 36, badgeW, badgeH, 16, 16);
        text(g, badgeText, badgeX + 14, 36 + 21, badgeFont, d.statusFg);

        // ---- Order number + timestamp
        // --------------------------------------------------------
        int y = headerHeight + 44;
        text(g, d.orderNumber, MARGIN, y, fontFor(d.orderNumber, Font.BOLD, 24f), CHARCOAL);
        Font timeFont = fontFor(d.timestamp, Font.PLAIN, 16f);
        int timeW = g.getFontMetrics(timeFont).stringWidth(d.timestamp);
        text(g, d.timestamp, SLIP_WIDTH - MARGIN - timeW, y, timeFont, MUTED);
        y += 28;

        // ---- Customer card
        // -------------------------------------------------------------------
        text(g, "CUSTOMER", MARGIN, y + 14, fontFor("CUSTOMER", Font.BOLD, 13f), MUTED);
        y += 26;

        int labelX = MARGIN + 18;
        int valueX = MARGIN + 150;
        int valueMaxWidth = SLIP_WIDTH - MARGIN - 18 - valueX;
        int lineHeight = 26;

        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] { "Name", d.customerName });
        rows.add(new String[] { "Phone", d.customerPhone });
        rows.add(new String[] { "Address", d.customerAddress });

        // measure card height
        int cardInner = 16;
        List<List<String>> wrapped = new ArrayList<>();
        for (String[] row : rows) {
            Font vf = fontFor(row[1], Font.PLAIN, 17f);
            List<String> lines = wrap(row[1], g.getFontMetrics(vf), valueMaxWidth);
            wrapped.add(lines);
            cardInner += Math.max(1, lines.size()) * lineHeight + 4;
        }
        cardInner += 8;

        g.setColor(WHITE);
        g.fillRoundRect(MARGIN, y, CONTENT_WIDTH, cardInner, 10, 10);
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1.5f));
        g.drawRoundRect(MARGIN, y, CONTENT_WIDTH, cardInner, 10, 10);

        int ry = y + 16 + 18;
        for (int i = 0; i < rows.size(); i++) {
            String label = rows.get(i)[0];
            text(g, label, labelX, ry, fontFor(label, Font.PLAIN, 15f), MUTED);
            for (String line : wrapped.get(i)) {
                text(g, line, valueX, ry, fontFor(line, i == 0 ? Font.BOLD : Font.PLAIN, 17f), CHARCOAL);
                ry += lineHeight;
            }
            if (wrapped.get(i).isEmpty()) {
                ry += lineHeight;
            }
            ry += 4;
        }
        y += cardInner + 30;

        // ---- Items table
        // -----------------------------------------------------------------------
        text(g, "ITEMS", MARGIN, y, fontFor("ITEMS", Font.BOLD, 13f), MUTED);
        y += 12;

        final int qtyRight = 486;
        final int unitRight = 632;
        final int subRight = SLIP_WIDTH - MARGIN - 14;
        final int itemX = MARGIN + 14;
        final int itemMaxWidth = 380 - itemX + MARGIN;

        int tableTop = y;
        int headerRowH = 40;
        g.setColor(CHARCOAL);
        g.fillRect(MARGIN, tableTop, CONTENT_WIDTH, headerRowH);
        Font thFont = fontFor("Item Qty Unit Price Subtotal", Font.BOLD, 15f);
        text(g, "Item", itemX, tableTop + 26, thFont, CREAM);
        rightText(g, "Qty", qtyRight, tableTop + 26, thFont, CREAM);
        rightText(g, "Unit Price", unitRight, tableTop + 26, thFont, CREAM);
        rightText(g, "Subtotal", subRight, tableTop + 26, thFont, CREAM);
        y = tableTop + headerRowH;

        g.setColor(WHITE);
        int rowsStart = y;
        List<Integer> rowBottoms = new ArrayList<>();
        // measure rows first so the white background is drawn beneath the text
        List<SlipItem> items = d.items;
        List<int[]> rowLayout = new ArrayList<>(); // [height]
        List<List<String>> nameLines = new ArrayList<>();
        List<List<String>> metaLines = new ArrayList<>();
        int total = 0;
        for (SlipItem it : items) {
            Font nf = fontFor(it.name, Font.BOLD, 17f);
            List<String> nLines = wrap(it.name, g.getFontMetrics(nf), itemMaxWidth);
            if (nLines.size() > 2) {
                nLines = new ArrayList<>(nLines.subList(0, 2));
            }
            Font mf = fontFor(it.meta, Font.PLAIN, 14f);
            List<String> mLines = it.meta.isBlank() ? List.of() : wrap(it.meta, g.getFontMetrics(mf), itemMaxWidth);
            if (mLines.size() > 2) {
                mLines = new ArrayList<>(mLines.subList(0, 2));
            }
            int h = 16 + nLines.size() * 23 + mLines.size() * 20 + 10;
            nameLines.add(nLines);
            metaLines.add(mLines);
            rowLayout.add(new int[] { Math.max(h, 52) });
            total += Math.max(h, 52);
        }
        if (items.isEmpty()) {
            total = 56;
        }
        g.fillRect(MARGIN, rowsStart, CONTENT_WIDTH, total);

        int cy = rowsStart;
        for (int i = 0; i < items.size(); i++) {
            SlipItem it = items.get(i);
            int rh = rowLayout.get(i)[0];
            int ty = cy + 16 + 17;
            for (String line : nameLines.get(i)) {
                text(g, line, itemX, ty, fontFor(line, Font.BOLD, 17f), CHARCOAL);
                ty += 23;
            }
            for (String line : metaLines.get(i)) {
                text(g, line, itemX, ty - 3, fontFor(line, Font.PLAIN, 14f), MUTED);
                ty += 20;
            }
            int numY = cy + 16 + 17;
            Font numFont = fontFor("0123456789", Font.PLAIN, 17f);
            rightText(g, String.valueOf(it.quantity), qtyRight, numY, numFont, CHARCOAL);
            rightText(g, it.unitPrice, unitRight, numY, numFont, CHARCOAL);
            rightText(g, it.subtotal, subRight, numY, fontFor("0123456789", Font.BOLD, 17f), CHARCOAL);

            cy += rh;
            rowBottoms.add(cy);
            if (i < items.size() - 1) {
                g.setColor(BORDER);
                g.setStroke(new BasicStroke(1f));
                g.drawLine(MARGIN, cy, MARGIN + CONTENT_WIDTH, cy);
            }
        }
        if (items.isEmpty()) {
            text(g, "No items recorded", itemX, rowsStart + 34, fontFor("No items", Font.PLAIN, 16f), MUTED);
            cy = rowsStart + total;
        }

        // crisp table border + column dividers
        int tableBottom = rowsStart + total;
        g.setColor(CHARCOAL);
        g.setStroke(new BasicStroke(2f));
        g.drawRect(MARGIN, tableTop, CONTENT_WIDTH, tableBottom - tableTop);
        y = tableBottom;

        // ---- Grand total
        // -----------------------------------------------------------------------
        int totalH = 64;
        g.setColor(CHARCOAL);
        g.fillRect(MARGIN, y, CONTENT_WIDTH, totalH);
        text(g, "GRAND TOTAL", itemX, y + 39, fontFor("GRAND TOTAL", Font.BOLD, 18f), CREAM);
        Font totalFont = fontFor(d.grandTotal, Font.BOLD, 28f);
        rightText(g, d.grandTotal, subRight, y + 42, totalFont, CREAM);
        y += totalH + 34;

        // ---- Footer
        // ------------------------------------------------------------------------------
        for (String line : d.footerLines) {
            Font ff = fontFor(line, Font.PLAIN, 15f);
            int w = g.getFontMetrics(ff).stringWidth(line);
            text(g, line, (SLIP_WIDTH - w) / 2, y, ff, MUTED);
            y += 24;
        }
        return y;
    }

    // ------------------------------------------------------------------------------------------
    // Slip content
    // ------------------------------------------------------------------------------------------

    private SlipData buildSlipData(Order order, Merchant merchant) {
        String currency = merchant.getCurrency() != null ? merchant.getCurrency() : "MMK";
        ZoneId zone = ZoneId.systemDefault();

        Map<UUID, Product> products = productRepository
                .findAllById(order.getItems().stream().map(OrderItem::getProductId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));

        List<SlipItem> items = new ArrayList<>();
        for (OrderItem item : order.getItems()) {
            Product p = products.get(item.getProductId());
            String name = p != null ? p.getName() : item.getSku();
            List<String> meta = new ArrayList<>();
            if (item.getVariantSku() != null && !item.getVariantSku().isBlank()) {
                meta.add("Variant " + item.getVariantSku());
            }
            if (item.getVariantAttributes() != null && !item.getVariantAttributes().isEmpty()) {
                item.getVariantAttributes().forEach((k, v) -> meta.add(k + ": " + v));
            } else if (p != null && p.getVariantAttributes() != null && !p.getVariantAttributes().isEmpty()) {
                p.getVariantAttributes().forEach((k, v) -> meta.add(k + ": " + v));
            }
            meta.add("SKU " + item.getSku());
            items.add(new SlipItem(
                    name,
                    String.join("  \u2022  ", meta),
                    item.getQuantity(),
                    money(item.getUnitPrice()),
                    money(item.getSubtotal())));
        }

        OrderStatus status = order.getStatus() != null ? order.getStatus() : OrderStatus.DRAFT;
        Color bg;
        Color fg;
        String label;
        switch (status) {
            case CONFIRMED -> {
                bg = new Color(0xDC, 0xFC, 0xE7);
                fg = new Color(0x16, 0x65, 0x34);
                label = "CONFIRMED";
            }
            case CANCELLED -> {
                bg = new Color(0xFE, 0xE2, 0xE2);
                fg = new Color(0x99, 0x1B, 0x1B);
                label = "CANCELLED";
            }
            case EXPIRED -> {
                bg = BORDER;
                fg = new Color(0x52, 0x52, 0x5B);
                label = "EXPIRED";
            }
            case PENDING -> {
                bg = new Color(0xFE, 0xF3, 0xC7);
                fg = new Color(0x92, 0x40, 0x0E);
                label = "PENDING";
            }
            default -> {
                bg = BORDER;
                fg = CHARCOAL;
                label = status.name();
            }
        }

        List<String> footer = new ArrayList<>();
        if (status == OrderStatus.PENDING && order.getExpiresAt() != null) {
            footer.add("Stock is held for " + OrderReservationService.RESERVATION_TTL_MINUTES
                    + " minutes - expires " + order.getExpiresAt().atZoneSameInstant(zone).format(SLIP_TIME_FMT));
        } else if (status == OrderStatus.CONFIRMED) {
            footer.add("Thank you for your purchase!");
        }
        footer.add("Generated " + OffsetDateTime.now().atZoneSameInstant(zone).format(SLIP_TIME_FMT));

        OffsetDateTime createdAt = order.getCreatedAt() != null ? order.getCreatedAt() : OffsetDateTime.now();

        return new SlipData(
                nonBlank(merchant.getName(), "Merchant"),
                order.getOrderNumber(),
                createdAt.atZoneSameInstant(zone).format(SLIP_TIME_FMT),
                label, bg, fg,
                nonBlank(order.getCustomerName(), "-"),
                nonBlank(order.getCustomerPhone(), "-"),
                nonBlank(order.getCustomerAddress(), "-"),
                items,
                money(order.getTotalAmount()) + " " + currency,
                footer);
    }

    private static String nonBlank(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }

    private static String money(BigDecimal amount) {
        NumberFormat nf = NumberFormat.getNumberInstance(Locale.US);
        nf.setMinimumFractionDigits(0);
        nf.setMaximumFractionDigits(2);
        return nf.format(amount != null ? amount : BigDecimal.ZERO);
    }

    // ------------------------------------------------------------------------------------------
    // Text + font helpers
    // ------------------------------------------------------------------------------------------

    private void text(Graphics2D g, String s, int x, int y, Font font, Color color) {
        g.setFont(font);
        g.setColor(color);
        g.drawString(s, x, y);
    }

    private void rightText(Graphics2D g, String s, int rightX, int y, Font font, Color color) {
        int w = g.getFontMetrics(font).stringWidth(s);
        text(g, s, rightX - w, y, font, color);
    }

    /**
     * Picks the first installed font (preferring Myanmar-capable families) that can
     * render every glyph of the
     * text, falling back to the logical "SansSerif" composite font.
     */
    private Font fontFor(String text, int style, float size) {
        String sample = text != null ? text : "";
        for (String family : FONT_CANDIDATES) {
            if (!Font.SANS_SERIF.equals(family) && !installed().contains(family)) {
                continue;
            }
            Font f = new Font(family, style, Math.round(size)).deriveFont(size);
            if (f.canDisplayUpTo(sample) == -1) {
                return f;
            }
        }
        return new Font(Font.SANS_SERIF, style, Math.round(size)).deriveFont(size);
    }

    private Set<String> installed() {
        Set<String> cached = installedFamilies;
        if (cached == null) {
            Set<String> found = new HashSet<>();
            try {
                for (String name : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()) {
                    found.add(name);
                }
            } catch (Exception | LinkageError ex) {
                log.debug("Unable to enumerate system fonts: {}", ex.toString());
            }
            installedFamilies = found;
            cached = found;
        }
        return cached;
    }

    private String fit(String s, FontMetrics fm, int maxWidth) {
        if (fm.stringWidth(s) <= maxWidth) {
            return s;
        }
        String ellipsis = "...";
        int end = s.length();
        while (end > 1 && fm.stringWidth(s.substring(0, end) + ellipsis) > maxWidth) {
            end--;
        }
        return s.substring(0, end) + ellipsis;
    }

    /**
     * Word-wraps text, breaking at spaces when possible and at arbitrary characters
     * otherwise (Burmese text has
     * no inter-word spaces).
     */
    private List<String> wrap(String s, FontMetrics fm, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (s == null || s.isBlank()) {
            return lines;
        }
        StringBuilder current = new StringBuilder();
        int lastSpace = -1;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            int len = Character.charCount(cp);
            current.appendCodePoint(cp);
            if (cp == ' ') {
                lastSpace = current.length() - 1;
            }
            if (fm.stringWidth(current.toString()) > maxWidth && current.length() > 1) {
                String line;
                String rest;
                if (lastSpace > 0) {
                    line = current.substring(0, lastSpace);
                    rest = current.substring(lastSpace + 1);
                } else {
                    // avoid splitting a Myanmar cluster: keep trailing combining marks with their
                    // base
                    int cut = current.length() - len;
                    while (cut > 1 && isCombiningMark(current.codePointAt(cut))) {
                        cut--;
                    }
                    line = current.substring(0, cut);
                    rest = current.substring(cut);
                }
                lines.add(line.trim());
                current = new StringBuilder(rest);
                lastSpace = -1;
            }
            i += len;
        }
        if (!current.toString().isBlank()) {
            lines.add(current.toString().trim());
        }
        return lines;
    }

    private static boolean isCombiningMark(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    // ------------------------------------------------------------------------------------------
    // View records
    // ------------------------------------------------------------------------------------------

    private record SlipItem(String name, String meta, int quantity, String unitPrice, String subtotal) {
    }

    private record SlipData(
            String merchantName,
            String orderNumber,
            String timestamp,
            String statusLabel,
            Color statusBg,
            Color statusFg,
            String customerName,
            String customerPhone,
            String customerAddress,
            List<SlipItem> items,
            String grandTotal,
            List<String> footerLines) {
    }
}
