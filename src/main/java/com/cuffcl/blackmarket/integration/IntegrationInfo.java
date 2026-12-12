package com.cuffcl.blackmarket.integration;

/** One line of the integration status screen. */
public record IntegrationInfo(String name, boolean installed, String version, boolean hooked, String note) {
}
