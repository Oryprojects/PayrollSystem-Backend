package com.ofps.model;

import com.ofps.model.CompensationRequest.Kind;
import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;

/**
 * One kind of pay in the company's compensation structure (V106): its least and most amount, and how many times a year one person
 * can have it. A request names its pay type, and its amount and yearly count are checked against this row. Read through
 * {@code CompensationStructure}; changed only by Admin, with a reason.
 */
@Entity
@Table(name = "compensation_pay_types")
@Data
public class CompensationPayType {

    @Id
    @Column(length = 40)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Kind kind;

    @Column(nullable = false, length = 120)
    private String label;

    /** What {@code minValue} and {@code maxValue} are measured in: RUPEES, PERCENT_OF_CTC or MONTHS_OF_PAY. */
    @Column(nullable = false, length = 20)
    private String basis;

    @Column(name = "min_value", nullable = false, precision = 15, scale = 2)
    private BigDecimal minValue;

    @Column(name = "max_value", nullable = false, precision = 15, scale = 2)
    private BigDecimal maxValue;

    /** 0 = no yearly limit. */
    @Column(name = "max_per_year", nullable = false)
    private int maxPerYear;

    /** False for a type the system creates itself (the arrears a raise owes): nobody proposes or edits it. */
    @Column(nullable = false)
    private boolean manual = true;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(length = 300)
    private String note;
}
