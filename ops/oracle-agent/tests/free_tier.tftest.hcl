mock_provider "oci" {
  mock_data "oci_identity_region_subscriptions" {
    defaults = { region_subscriptions = [{ region_name = "us-ashburn-1", is_home_region = true, region_key = "IAD", state = "READY", tenancy_id = "test-tenancy" }] }
  }
  mock_data "oci_core_images" {
    defaults = { images = [{
      id                       = "test-image", agent_features = [], base_image_id = null, billable_size_in_gbs = null,
      compartment_id           = null, create_image_allowed = true, defined_tags = {}, display_name = "Ubuntu",
      freeform_tags            = {}, image_source_details = [], instance_id = null, launch_mode = null,
      launch_options           = [], listing_type = null, operating_system = "Canonical Ubuntu",
      operating_system_version = "24.04", size_in_mbs = null, state = "AVAILABLE", time_created = null
    }] }
  }
}

variables {
  profile             = "fixture"
  region              = "us-ashburn-1"
  tenancy_id          = "test-tenancy"
  compartment_id      = "test-compartment"
  availability_domain = "test-ad"
  subnet_id           = "test-subnet"
  ssh_public_key      = "test-public-key"
}

run "bounded_instance" {
  command = plan
  assert {
    condition = (
      oci_core_instance.agent.shape == "VM.Standard.A1.Flex" &&
      oci_core_instance.agent.shape_config[0].ocpus == 2 &&
      oci_core_instance.agent.shape_config[0].memory_in_gbs == 12 &&
      tonumber(oci_core_instance.agent.source_details[0].boot_volume_size_in_gbs) == 50 &&
      length(oci_core_instance.agent.metadata.user_data) < 32000
    )
    error_message = "Unexpected VM size or oversized instance metadata."
  }
}

run "reject_non_home_region" {
  command = plan
  variables { region = "us-phoenix-1" }
  expect_failures = [oci_core_instance.agent]
}
