terraform {
  required_version = ">= 1.5.0"
  required_providers {
    oci = { source = "oracle/oci", version = "~> 7.0" }
  }
}

variable "region" { type = string }
variable "tenancy_id" { type = string }
variable "compartment_id" { type = string }
variable "subnet_id" { type = string }
variable "availability_domain" { type = string }
variable "ssh_public_key" { type = string }
variable "profile" {
  type    = string
  default = "DEFAULT"
}

provider "oci" {
  region              = var.region
  config_file_profile = var.profile
}

data "oci_identity_region_subscriptions" "tenancy" { tenancy_id = var.tenancy_id }
data "oci_core_images" "ubuntu" {
  compartment_id           = var.compartment_id
  operating_system         = "Canonical Ubuntu"
  operating_system_version = "24.04"
  shape                    = "VM.Standard.A1.Flex"
  sort_by                  = "TIMECREATED"
  sort_order               = "DESC"
}

resource "oci_core_instance" "agent" {
  compartment_id      = var.compartment_id
  availability_domain = var.availability_domain
  display_name        = "peerphotos-agent"
  shape               = "VM.Standard.A1.Flex"
  shape_config {
    ocpus         = 2
    memory_in_gbs = 12
  }
  source_details {
    source_type             = "image"
    source_id               = data.oci_core_images.ubuntu.images[0].id
    boot_volume_size_in_gbs = 50
  }
  create_vnic_details {
    subnet_id        = var.subnet_id
    assign_public_ip = true
  }
  instance_options { are_legacy_imds_endpoints_disabled = true }
  metadata = {
    ssh_authorized_keys = var.ssh_public_key
    user_data = base64encode(join("\n", ["#cloud-config", yamlencode({
      package_update = true
      packages       = ["docker.io", "git", "gh", "python3"]
      write_files = [for name in ["worker.py", "tests.Dockerfile", "bootstrap.sh", "peerphotos-agent.service", "peerphotos-agent.timer"] : {
        path        = "/opt/peerphotos-agent/${name}"
        permissions = "0644"
        content     = file("${path.module}/${name}")
      }]
      runcmd = [["bash", "/opt/peerphotos-agent/bootstrap.sh"]]
    })]))
  }
  lifecycle {
    precondition {
      condition     = contains([for r in data.oci_identity_region_subscriptions.tenancy.region_subscriptions : r.region_name if r.is_home_region], var.region)
      error_message = "Always Free compute and storage must be in the tenancy home region."
    }
  }
}

output "ssh_destination" { value = "ubuntu@${oci_core_instance.agent.public_ip}" }
