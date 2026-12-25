package com.algotrade.orderservice.broker.model;

/**
 * Which margin an order uses, and whether the broker closes the position by itself.
 * <ul>
 *   <li>CNC: delivery, equity; never squared off</li>
 *   <li>MIS: intraday; the broker squares the position off before the close</li>
 *   <li>NRML: futures and options carried overnight</li>
 *   <li>MTF: margin trading facility, equity</li>
 * </ul>
 */
public enum Product {
	CNC, MIS, NRML, MTF
}
