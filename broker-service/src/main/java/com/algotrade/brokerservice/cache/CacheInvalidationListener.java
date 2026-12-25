package com.algotrade.brokerservice.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Listens for {@link CacheInvalidationBus} messages. Spring's own container stops the whole service
 * from starting when Redis is down; this one connects in the background and tries again every
 * {@code app.cache.listener-retry}, so a Redis outage only means other instances' changes are seen when
 * an entry expires. Once connected, the container itself reconnects after a lost connection.
 */
public class CacheInvalidationListener implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(CacheInvalidationListener.class);

	private final RedisMessageListenerContainer container;
	private boolean connected;
	private boolean warned;

	public CacheInvalidationListener(RedisConnectionFactory connections, CacheInvalidationBus bus, long recoveryMillis) {
		this(new RedisMessageListenerContainer());
		container.setConnectionFactory(connections);
		container.addMessageListener(bus, new ChannelTopic(CacheInvalidationBus.CHANNEL));
		container.setRecoveryInterval(recoveryMillis);
		container.afterPropertiesSet();
	}

	CacheInvalidationListener(RedisMessageListenerContainer container) {
		this.container = container;
	}

	@Scheduled(fixedDelayString = "${app.cache.listener-retry:10000}")
	public synchronized void connect() {
		if (connected) {
			return;
		}
		try {
			container.start();
			connected = true;
			log.info("Listening for cache invalidations from the other instances");
		} catch (RuntimeException e) {
			container.stop(); // a failed start leaves it marked as running: the next try would do nothing
			if (!warned) {
				warned = true;
				log.warn("Redis is down: no cache invalidations from other instances until it is back ({})", e.getMessage());
			}
		}
	}

	@Override
	public void destroy() throws Exception {
		container.destroy();
	}
}
