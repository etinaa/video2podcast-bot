package com.video2podcast.config;

import com.video2podcast.media.AudioPreparer;
import com.video2podcast.media.DefaultProcessRunner;
import com.video2podcast.media.EgressProxy;
import com.video2podcast.media.FfmpegRunner;
import com.video2podcast.media.HostResolver;
import com.video2podcast.media.ProcessRunner;
import com.video2podcast.media.UpstreamConnector;
import com.video2podcast.media.UrlValidator;
import com.video2podcast.media.YtDlpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class MediaConfig {

  @Bean
  @ConditionalOnMissingBean(ProcessRunner.class)
  ProcessRunner processRunner() {
    return new DefaultProcessRunner();
  }

  @Bean
  @ConditionalOnMissingBean(HostResolver.class)
  HostResolver hostResolver() {
    return HostResolver.system();
  }

  @Bean
  @ConditionalOnMissingBean(UpstreamConnector.class)
  UpstreamConnector upstreamConnector() {
    return UpstreamConnector.direct();
  }

  @Bean(initMethod = "start", destroyMethod = "close")
  EgressProxy egressProxy(HostResolver resolver, UpstreamConnector connector) {
    return new EgressProxy(resolver, connector);
  }

  @Bean
  UrlValidator urlValidator(HostResolver resolver) {
    return new UrlValidator(resolver);
  }

  @Bean
  YtDlpClient ytDlpClient(
      ProcessRunner runner, UrlValidator validator, EgressProxy proxy, AppProperties props) {
    return new YtDlpClient(runner, validator, proxy, props.jobs());
  }

  @Bean
  FfmpegRunner ffmpegRunner(ProcessRunner runner, AppProperties props) {
    return new FfmpegRunner(runner, props.jobs());
  }

  @Bean
  AudioPreparer audioPreparer(FfmpegRunner ffmpeg) {
    return new AudioPreparer(ffmpeg);
  }
}
