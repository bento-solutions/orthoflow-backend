package com.orthoflow.dataimport.application;

/** What a file can bring in. The order settles a tie when a file could be read as two of them. */
public enum ImportKind {
    PATIENTS,
    APPOINTMENTS,
    TREATMENTS,
    STOCK,
    SUPPLIERS
}
