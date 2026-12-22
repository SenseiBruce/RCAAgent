package com.rca.agent.status;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/rca/status}: what this service is set up to do, and the settings that stop it
 * from working, so a missing key or a webhook that is off shows up before the first incident.
 */
@RestController
@RequestMapping("/api/v1/rca")
public class StatusController {

  private final SetupStatusService statusService;

  public StatusController(SetupStatusService statusService) {
    this.statusService = statusService;
  }

  /**
   * Returns the setup status. Always {@code 200}; {@code ready} says whether analyses can work.
   *
   * @return the status
   */
  @GetMapping("/status")
  public SetupStatus status() {
    return statusService.status();
  }
}
