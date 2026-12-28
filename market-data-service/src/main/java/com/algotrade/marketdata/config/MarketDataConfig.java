package com.algotrade.marketdata.config;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.FeedAssembler;
import com.algotrade.marketdata.feed.FeedSchedule;
import com.algotrade.marketdata.fyers.FyersFeed;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.market.ParticipantPositions;
import com.algotrade.marketdata.nse.NseArchive;
import com.algotrade.marketdata.nse.NseParticipantSource;
import com.algotrade.marketdata.nse.NseReferenceSource;
import com.algotrade.marketdata.port.ParticipantSource;
import com.algotrade.marketdata.port.ReferenceSource;
import com.algotrade.marketdata.reference.ReferenceIndex;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * The service's parts: a feed for each broker, and what comes from the exchange and is the same for all. A broker
 * that is turned off never has a session read, and without any on INTERNAL_API_KEY is not needed.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BrokerServiceProperties.class)
public class MarketDataConfig {

	@Bean
	BrokerFeeds brokerFeeds(ReferenceIndex reference, JdbcTemplate jdbc, MarketDataProperties properties,
			BrokerServiceProperties brokerService, Clock clock) {
		FeedAssembler assembler = new FeedAssembler(reference, jdbc, clock);
		return new BrokerFeeds(List.of(
				assembler.assemble(KiteFeed.adapter(properties,
						sessions(KiteFeed.BROKER, properties.kite().enabled(), brokerService, clock), clock)),
				assembler.assemble(FyersFeed.adapter(properties,
						sessions(FyersFeed.BROKER, properties.fyers().enabled(), brokerService, clock), clock))),
				properties.feedOrder(), properties.pricesFrom());
	}

	private static BrokerSessions sessions(Broker broker, boolean enabled, BrokerServiceProperties brokerService, Clock clock) {
		return enabled ? new BrokerServiceSessions(broker.code(), brokerService, clock) : userId -> Optional.empty();
	}

	@Bean
	FeedSchedule feedSchedule(BrokerFeeds feeds) {
		return new FeedSchedule(feeds);
	}

	@Bean
	NseArchive nseArchive(MarketDataProperties properties) {
		return new NseArchive(properties.reference());
	}

	@Bean
	ReferenceSource referenceSource(NseArchive archive, MarketDataProperties properties) {
		return new NseReferenceSource(archive, properties.reference());
	}

	@Bean
	ReferenceIndex referenceIndex(ReferenceSource source, MarketDataProperties properties, Clock clock) {
		return new ReferenceIndex(source, properties.reference(), clock,
				task -> Thread.ofVirtual().name("exchange-lists").start(task));
	}

	@Bean
	ParticipantSource participantSource(NseArchive archive, MarketDataProperties properties) {
		return new NseParticipantSource(archive, properties.market().participants());
	}

	@Bean
	ParticipantPositions participantPositions(ParticipantSource source, MarketDataProperties properties, Clock clock) {
		return new ParticipantPositions(source, properties.market(), clock);
	}
}
