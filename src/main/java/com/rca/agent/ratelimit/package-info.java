/**
 * Per-client limits on the requests that call the LLM, so one client or a runaway script can't run
 * up the provider bill or crowd out everyone else.
 */
package com.rca.agent.ratelimit;
