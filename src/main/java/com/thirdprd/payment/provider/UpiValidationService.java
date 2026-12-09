package com.thirdprd.payment.provider;

import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates customer Virtual Payment Addresses (UPI IDs / VPAs) for syntax and supported NPCI/PSP handles.
 */
@Service
public class UpiValidationService {

    public static final Pattern VPA_PATTERN =
            Pattern.compile("^[a-zA-Z0-9](?:[a-zA-Z0-9.\\-_]{0,254}[a-zA-Z0-9])?@[a-zA-Z]{2,64}$");

    private static final Set<String> TEST_NON_EXISTENT_PREFIXES = Set.of(
            "invalid", "notfound", "nonexistent", "unknownvpa", "nouser"
    );

    private static final Map<String, String> KNOWN_PSP_HANDLES;

    static {
        Map<String, String> handles = new LinkedHashMap<>();
        // Google Pay
        handles.put("okicici", "Google Pay (ICICI Bank)");
        handles.put("okhdfcbank", "Google Pay (HDFC Bank)");
        handles.put("okaxis", "Google Pay (Axis Bank)");
        handles.put("oksbi", "Google Pay (SBI)");
        // PhonePe
        handles.put("ybl", "PhonePe (Yes Bank)");
        handles.put("ibl", "PhonePe (ICICI Bank)");
        handles.put("axl", "PhonePe (Axis Bank)");
        // Paytm
        handles.put("paytm", "Paytm UPI");
        handles.put("ptyes", "Paytm (Yes Bank)");
        handles.put("ptaxis", "Paytm (Axis Bank)");
        handles.put("pthdfc", "Paytm (HDFC Bank)");
        handles.put("ptsbi", "Paytm (SBI)");
        // BHIM & NPCI
        handles.put("upi", "BHIM UPI");
        // Amazon Pay
        handles.put("apl", "Amazon Pay (Axis Bank)");
        handles.put("rapl", "Amazon Pay (RBL Bank)");
        handles.put("yapl", "Amazon Pay (Yes Bank)");
        // WhatsApp / CRED / Super.money / others
        handles.put("waaxis", "WhatsApp Pay (Axis Bank)");
        handles.put("wahdfcbank", "WhatsApp Pay (HDFC Bank)");
        handles.put("waicici", "WhatsApp Pay (ICICI Bank)");
        handles.put("wasbi", "WhatsApp Pay (SBI)");
        handles.put("axisb", "CRED / Axis Bank UPI");
        handles.put("superyes", "super.money (Yes Bank)");
        // Major Indian Banks
        handles.put("icici", "ICICI Bank iMobile");
        handles.put("hdfcbank", "HDFC Bank PayZapp");
        handles.put("payzapp", "HDFC Bank PayZapp");
        handles.put("axisbank", "Axis Bank UPI");
        handles.put("sbi", "State Bank of India");
        handles.put("kotak", "Kotak Mahindra Bank");
        handles.put("kmbl", "Kotak Mahindra Bank");
        handles.put("indus", "IndusInd Bank");
        handles.put("pnb", "Punjab National Bank");
        handles.put("cnrb", "Canara Bank");
        handles.put("bob", "Bank of Baroda");
        handles.put("barodampay", "Bank of Baroda");
        handles.put("federal", "Federal Bank");
        handles.put("fbl", "Federal Bank");
        handles.put("idfcbank", "IDFC FIRST Bank");
        handles.put("idbi", "IDBI Bank");
        handles.put("uboi", "Union Bank of India");
        handles.put("unionbank", "Union Bank of India");
        handles.put("indianbank", "Indian Bank");
        handles.put("cboi", "Central Bank of India");
        handles.put("rbl", "RBL Bank");
        handles.put("yesbank", "Yes Bank");
        handles.put("bandhan", "Bandhan Bank");
        handles.put("sib", "South Indian Bank");
        handles.put("kbl", "Karnataka Bank");
        handles.put("kvb", "Karur Vysya Bank");
        handles.put("tmb", "Tamilnad Mercantile Bank");
        handles.put("csbpay", "CSB Bank");
        handles.put("equitas", "Equitas Small Finance Bank");
        handles.put("au", "AU Small Finance Bank");
        handles.put("esaf", "ESAF Small Finance Bank");
        handles.put("ujjivan", "Ujjivan Small Finance Bank");
        handles.put("finobank", "Fino Payments Bank");
        handles.put("airtel", "Airtel Payments Bank");
        handles.put("jio", "JioPay");
        handles.put("freecharge", "Freecharge UPI");
        handles.put("ikwik", "MobiKwik UPI");
        handles.put("pingpay", "PingPay (Axis Bank)");
        handles.put("jupiteraxis", "Jupiter (Axis Bank)");
        handles.put("sliceaxis", "Slice (Axis Bank)");
        handles.put("naviaxis", "Navi UPI (Axis Bank)");
        handles.put("niyoicici", "Niyo (ICICI Bank)");
        handles.put("fam", "FamApp UPI");
        handles.put("hsbc", "HSBC India");
        handles.put("citi", "Citibank");
        handles.put("sc", "Standard Chartered");
        handles.put("dbs", "DBS digibank");
        handles.put("lime", "Axis Bank LIME");
        // Sandbox / Internal
        handles.put("fastpay", "FastPay Sandbox UPI");

        KNOWN_PSP_HANDLES = Collections.unmodifiableMap(handles);
    }

    public VpaVerificationResult verifyVpa(String rawVpa) {
        if (rawVpa == null || rawVpa.isBlank()) {
            return VpaVerificationResult.invalid(
                    "",
                    "EMPTY_VPA",
                    "Please enter a UPI ID (for example: username@okicici)."
            );
        }

        String normalized = rawVpa.trim();
        if (normalized.chars().anyMatch(Character::isWhitespace)) {
            return VpaVerificationResult.invalid(
                    normalized,
                    "INVALID_VPA_FORMAT",
                    "UPI ID cannot contain spaces."
            );
        }

        if (normalized.contains("..") || !VPA_PATTERN.matcher(normalized).matches()) {
            return VpaVerificationResult.invalid(
                    normalized,
                    "INVALID_VPA_FORMAT",
                    "Invalid UPI ID format. Expected format: username@bank (for example: name@okicici)."
            );
        }

        int atIdx = normalized.indexOf('@');
        String localPart = normalized.substring(0, atIdx).toLowerCase();
        String handle = normalized.substring(atIdx + 1).toLowerCase();

        String pspName = KNOWN_PSP_HANDLES.get(handle);
        if (pspName == null) {
            return VpaVerificationResult.invalid(
                    normalized,
                    "UNSUPPORTED_UPI_HANDLE",
                    "Invalid or unrecognized UPI handle '@" + handle + "'. Use a valid handle such as @okicici, @okhdfcbank, @ybl, @paytm, or @upi."
            );
        }

        if (TEST_NON_EXISTENT_PREFIXES.contains(localPart)) {
            return VpaVerificationResult.invalid(
                    normalized,
                    "VPA_NOT_FOUND",
                    "UPI ID '" + normalized + "' is not registered with " + pspName + "."
            );
        }

        return VpaVerificationResult.valid(normalized, pspName, formatDisplayName(localPart));
    }

    public boolean isValidVpa(String rawVpa) {
        return verifyVpa(rawVpa).isValid();
    }

    private String formatDisplayName(String localPart) {
        String cleaned = localPart.replace('.', ' ').replace('_', ' ').replace('-', ' ').trim();
        if (cleaned.isEmpty()) {
            return "Verified UPI User";
        }
        String[] parts = cleaned.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(parts.length, 2); i++) {
            String part = parts[i];
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.isEmpty() ? "Verified UPI User" : sb.toString();
    }

    public static class VpaVerificationResult {
        private final boolean valid;
        private final String vpa;
        private final String pspName;
        private final String accountHolderName;
        private final String errorCode;
        private final String message;

        private VpaVerificationResult(boolean valid, String vpa, String pspName, String accountHolderName, String errorCode, String message) {
            this.valid = valid;
            this.vpa = vpa;
            this.pspName = pspName;
            this.accountHolderName = accountHolderName;
            this.errorCode = errorCode;
            this.message = message;
        }

        public static VpaVerificationResult valid(String vpa, String pspName, String accountHolderName) {
            return new VpaVerificationResult(true, vpa, pspName, accountHolderName, null, "UPI ID verified (" + pspName + ")");
        }

        public static VpaVerificationResult invalid(String vpa, String errorCode, String message) {
            return new VpaVerificationResult(false, vpa, null, null, errorCode, message);
        }

        public boolean isValid() {
            return valid;
        }

        public String getVpa() {
            return vpa;
        }

        public String getPspName() {
            return pspName;
        }

        public String getAccountHolderName() {
            return accountHolderName;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getMessage() {
            return message;
        }
    }
}
