package com.thirdprd.payment.ledger.dto;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.ledger.entity.LedgerEntry;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Typed ledger response extending {@link ApiResponse} so standard {@code data} envelope
 * consumers and legacy top-level ledger consumers remain compatible.
 */
public class LedgerResponse extends ApiResponse<LedgerResponse.LedgerData> {

    public LedgerResponse() {
    }

    public LedgerResponse(UUID merchantId, Long netBalance, List<LedgerEntry> entries) {
        super(true, new LedgerData(merchantId, netBalance, entries != null ? entries.size() : 0, entries), null, Instant.now());
    }

    public UUID getMerchantId() {
        return getData() != null ? getData().getMerchantId() : null;
    }

    public Long getNetBalance() {
        return getData() != null ? getData().getNetBalance() : null;
    }

    public int getCount() {
        return getData() != null ? getData().getCount() : 0;
    }

    public List<LedgerEntry> getEntries() {
        return getData() != null ? getData().getEntries() : List.of();
    }

    public static class LedgerData {
        private UUID merchantId;
        private Long netBalance;
        private int count;
        private List<LedgerEntry> entries;

        public LedgerData() {
        }

        public LedgerData(UUID merchantId, Long netBalance, int count, List<LedgerEntry> entries) {
            this.merchantId = merchantId;
            this.netBalance = netBalance;
            this.count = count;
            this.entries = entries;
        }

        public UUID getMerchantId() {
            return merchantId;
        }

        public void setMerchantId(UUID merchantId) {
            this.merchantId = merchantId;
        }

        public Long getNetBalance() {
            return netBalance;
        }

        public void setNetBalance(Long netBalance) {
            this.netBalance = netBalance;
        }

        public int getCount() {
            return count;
        }

        public void setCount(int count) {
            this.count = count;
        }

        public List<LedgerEntry> getEntries() {
            return entries;
        }

        public void setEntries(List<LedgerEntry> entries) {
            this.entries = entries;
        }
    }
}
