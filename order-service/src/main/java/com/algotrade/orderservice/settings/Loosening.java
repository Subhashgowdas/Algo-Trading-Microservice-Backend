package com.algotrade.orderservice.settings;

/**
 * Which way a change takes more risk. UP: a higher value is looser (risk per trade). DOWN: a lower
 * value is looser (pause after a loss; for a yes/no setting, turning it off). NONE: neither.
 */
public enum Loosening {
	UP, DOWN, NONE
}
