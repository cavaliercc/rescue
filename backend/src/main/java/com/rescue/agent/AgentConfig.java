package com.rescue.agent;

import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AgentConfig {

    @Bean
    public AgentToolRegistry agentToolRegistry(RescueAgentTools rescueTools, ObjectMapper mapper) {
        return new AgentToolRegistry(rescueTools.all(), mapper);
    }
}
