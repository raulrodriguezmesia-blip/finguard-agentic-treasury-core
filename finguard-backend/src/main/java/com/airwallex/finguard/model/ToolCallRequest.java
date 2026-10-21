package com.airwallex.finguard.model;

import java.math.BigDecimal;

public class ToolCallRequest {
    private String requestId;
    private String toolName;
    private BigDecimal amount;
    private String accountId;
    private BigDecimal accountBalance;

    public ToolCallRequest() {}

    public ToolCallRequest(String requestId, String toolName, BigDecimal amount,
                           String accountId, BigDecimal accountBalance) {
        this.requestId = requestId;
        this.toolName = toolName;
        this.amount = amount;
        this.accountId = accountId;
        this.accountBalance = accountBalance;
    }

    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getAccountId() { return accountId; }
    public void setAccountId(String accountId) { this.accountId = accountId; }
    public BigDecimal getAccountBalance() { return accountBalance; }
    public void setAccountBalance(BigDecimal accountBalance) { this.accountBalance = accountBalance; }
}
