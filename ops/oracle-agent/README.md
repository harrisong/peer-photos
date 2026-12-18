# PeerPhotos Oracle agent

One Ubuntu 24.04 ARM VM runs Ollama with `qwen2.5-coder:7b` on CPU and a persistent systemd timer. Every half hour it checks current `main` CI failures and open GitHub issues labeled **`agent:ready`**. It also runs the web and relay unit tests whenever `main` changes and at least every six hours. The existing hosted workflows run Chromium end-to-end tests, Android instrumentation and iPhone simulator tests. The Oracle VM does not run Xcode or claim simulator coverage from a Linux unit-test pass.

Use the label on a feature issue with concrete acceptance criteria, e.g. “On Android, include the capture date under the full-screen photo; leave it hidden when unavailable.” The agent selects relevant files, asks the local model for exact edits, and applies only unambiguous edits to approved product/test paths. Candidate tests run without network, credentials or host mounts. Only passing candidates can get a **draft PR**. Native and end-to-end validation still need PR CI. The agent does not merge or deploy changes. It attempts one task per cycle, limits outstanding agent PRs to three, and backs off unsuccessful tasks for a day. No model calls are made when the queue and tests are clear.

## Provisioning prerequisites

* Configure an OCI API profile on the deploying machine (private key stays there). Obtain the tenancy and compartment OCIDs, home region, availability-domain name, an existing public subnet OCID with internet egress, and an SSH **public** key. Restrict inbound SSH to your admin IP in the subnet/NSG. No agent or model API needs to be public.
* **Check remaining tenancy-wide allowances first.** This stack adds one `VM.Standard.A1.Flex` at **2 OCPUs / 12 GB**, and a **50 GB** boot volume. Oracle currently lists 1,500 A1 OCPU-hours and 9,000 GB-hours per month and 200 GB combined home-region block storage. This VM fits for a full month only if sufficient allowance remains, including usage earlier in the month. A valid plan is not a billing check. Don't apply if capacity or free allowance is unavailable; there is no paid fallback. Oracle can reclaim idle instances, so Always Free isn't an uptime guarantee. [Oracle terms and limits](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm).
* Install OpenTofu on the deploying machine. The VM is dedicated to the agent. Its trusted coordinator can use Docker; neither generated code nor the model has access to the Docker socket. Use a dedicated GitHub credential, not a developer's existing CLI login. A fine-grained token for **only `harrisong/peer-photos`** needs Contents and Pull requests **read/write**, Actions and Issues **read**, plus Metadata read. Protect `main` with a review rule that the agent account cannot bypass.

## Deploy

In this directory create an untracked `terraform.tfvars` with the following non-secret inputs:

```hcl
profile             = "DEFAULT"
region              = "<tenancy home region>"
tenancy_id          = "ocid1.tenancy..."
compartment_id      = "ocid1.compartment..."
subnet_id           = "ocid1.subnet..."
availability_domain = "<full AD name>"
ssh_public_key      = "ssh-ed25519 ..."
```

```sh
tofu init
tofu plan -out=agent.tfplan
# After confirming free quota, the image, and the plan for one new instance:
tofu apply agent.tfplan
host=$(tofu output -raw ssh_destination)
ssh "$host" 'cloud-init status --wait && sudo docker exec peerphotos-model ollama list'
```

Cloud-init installs the worker and its timer and downloads the local model. **No token is in cloud-init, git or OpenTofu state.** Set the repository label once from an authorized maintainer login: `gh label create agent:ready --repo harrisong/peer-photos --color 276EF1 --description 'Approved for the OCI feature agent'` (skip if it exists). Supply a protected token file on the deploying machine via stdin:

```sh
ssh "$host" 'sudo install -m 0600 /dev/stdin /etc/peerphotos-agent/github.token' < "$PEERPHOTOS_TOKEN_FILE"
ssh "$host" 'sudo systemctl start peerphotos-agent.service'
ssh "$host" 'systemctl list-timers peerphotos-agent.timer; sudo journalctl -u peerphotos-agent.service -n 40 --no-pager'
```

Check for a successful baseline test run and verify the first labeled feature produces a draft PR. If migrating from the workstation repair agent, pause its **repair automation** after verification to avoid duplicate investigations; keep the GitHub nightly tests enabled. The token is read afresh on each service start. Renew it before expiration.

## Operate

* Timer and model restart after reboot. Logs: `journalctl -u peerphotos-agent.service`. If bootstrap failed, inspect `/var/log/cloud-init-output.log`, correct the cause and rerun `sudo bash /opt/peerphotos-agent/bootstrap.sh`.
* To update the worker on an existing VM, install reviewed files from this directory into `/opt/peerphotos-agent/` as root when no cycle is running, then rerun `bootstrap.sh`. Changing instance metadata alone does not rerun cloud-init on an existing VM.
* Pause new work: `sudo systemctl disable --now peerphotos-agent.timer`. Resume: `sudo systemctl enable --now peerphotos-agent.timer`. To stop inference as well, wait for any active cycle to finish and run `sudo docker stop peerphotos-model`.
* For decommissioning, review `tofu plan -destroy` before destroying the VM and its boot volume. Keep the local state private and backed up. PRs and issue history remain in GitHub.
