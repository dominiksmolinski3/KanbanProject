variable "resource_group_name" {
  type        = string
  description = "The name of the resource group."
}

variable "subscription_id" {
  type        = string
  nullable    = true
  description = "Optional Azure subscription ID used by the azurerm provider. Leave unset to use the active Azure CLI subscription (az account show)."
  default     = null
}

variable "location" {
  type        = string
  description = "The Azure region where resources will be deployed."
}

variable "env" {
  type        = string
  description = "The environment name (e.g., dev, prod)."
}

variable "github_repository_owner" {
  type        = string
  description = "Owner of the GHCR namespace the app image is pulled from. This has to be the account kanban-cd.yml pushes to, and the workflow publishes under the repository owner — so on a fork it is the fork's owner, not the upstream's. Pointing it elsewhere plans cleanly and then fails at pull time."
}

variable "ghcr_username" {
  type        = string
  description = "GitHub account used to authenticate the image pull from GHCR. Required when ghcr_token is set. Leave empty only if the package is public — GHCR does not accept an Azure managed identity, so a private package needs a token here."
  default     = ""
}

variable "ghcr_token" {
  type        = string
  sensitive   = true
  description = "Personal access token with read:packages, stored in Key Vault and read by the Container App. Empty means the package must be public, or the pull fails with ImagePullBackOff and no way to authenticate."
  default     = ""
}

variable "app_image_tag" {
  type        = string
  description = "Tag for the application container image - an immutable value such as the git SHA the CD pipeline pushed. Required: a deploy has to name the build it deploys, and a mutable tag like \"latest\" renders an identical template every apply and therefore never rolls a revision."

  validation {
    condition     = can(regex("^[a-zA-Z0-9_][a-zA-Z0-9._-]{0,127}$", var.app_image_tag))
    error_message = "The app_image_tag must be a valid OCI image tag: 1-128 characters of A-Za-z0-9._- starting with a letter, digit, or underscore. An empty tag renders an unpullable image reference such as \"ghcr.io/<owner>/kanbanproject-app:\"."
  }
}

variable "api_max_replicas" {
  description = "Upper bound on API replicas. Phase 4 of the container-split plan: safe to raise once all state that used to live in one JVM has moved somewhere every replica can see it - the outbox claim, the deadline sweep claim, AuthRateLimiter's Redis-backed escalation, and the STOMP broker relay. See the module variable of the same name."
  type        = number
  default     = 1

  validation {
    condition     = var.api_max_replicas >= 1
    error_message = "The api_max_replicas must be at least 1."
  }
}

variable "api_db_connection_budget" {
  description = "How many PostgreSQL connections the whole API fleet may hold, divided by api_max_replicas to reach each replica's Hikari maximum-pool-size. Must fit inside the SKU's usable connections (module.postgres.usable_connections), which the check block below asserts. Raise it with api_max_replicas, not instead of it - the two multiply."
  type        = number
  default     = 10

  validation {
    condition     = var.api_db_connection_budget >= 1
    error_message = "The api_db_connection_budget must be at least 1."
  }
}

variable "web_max_replicas" {
  description = "Upper bound on edge replicas. nginx serving files from its own image holds no state, so nothing here has to move before this can. It is a ceiling on API throughput as well, since all /api traffic passes through it - raising it does not raise api_max_replicas, and is not a way around it."
  type        = number
  default     = 1

  validation {
    condition     = var.web_max_replicas >= 1
    error_message = "The web_max_replicas must be at least 1."
  }
}

variable "ingress_source_address_prefixes" {
  description = "Source ranges the backend subnet NSG allows to reach the container app on 80/443. Leave at Internet for a publicly reachable environment; narrow to office/CI CIDRs otherwise."
  type        = list(string)
  default     = ["Internet"]
}

variable "key_vault_allowed_ips" {
  description = <<-EOT
    Public IPv4 addresses or CIDR ranges allowed through the Key Vault firewall, in addition
    to its private endpoint. Terraform writes secrets over the data plane, so whoever runs
    `terraform apply` from outside the VNet has to appear in this list. Record stable egress
    addresses here (a self-hosted runner, an office range); for local development set your own
    address in the gitignored dev.local.tfvars rather than committing it.
  EOT
  type        = list(string)
  default     = []

  validation {
    condition = alltrue([
      for ip in var.key_vault_allowed_ips :
      can(cidrnetmask(strcontains(ip, "/") ? ip : "${ip}/32"))
    ])
    error_message = "Every key_vault_allowed_ips entry must be an IPv4 address (203.0.113.42) or CIDR range (203.0.113.0/24). Azure rejects the whole ACL if one entry is malformed."
  }
}

variable "key_vault_allow_azure_services_bypass" {
  description = "Allow trusted Azure services to bypass Key Vault firewall."
  type        = bool
  default     = true
}

variable "key_vault_purge_protection_enabled" {
  description = "Block permanent deletion of the Key Vault. Once an apply enables this, Azure will not let any later apply turn it off."
  type        = bool
  default     = true
}

variable "key_vault_soft_delete_retention_days" {
  description = "Days a deleted Key Vault stays recoverable and its name stays reserved. Azure treats this as immutable, so changing it replaces the vault."
  type        = number
  default     = 90
}

variable "key_vault_purge_soft_delete_on_destroy" {
  description = "Whether terraform destroy permanently purges the Key Vault instead of leaving it soft-deleted. Only meaningful when key_vault_purge_protection_enabled is false."
  type        = bool
  default     = false
}

variable "key_vault_network_default_action" {
  description = "Key Vault network ACL default action: Allow or Deny. For dev you may set Allow."
  type        = string
  default     = "Deny"
}

variable "extra_cors_origins" {
  description = "Additional browser origins allowed to call this API, beyond the app's own generated Container Apps URL (which is always included automatically). Set this to a production custom domain, e.g. [\"https://kanbanproject.pl\", \"https://www.kanbanproject.pl\"]."
  type        = list(string)
  default     = []
}

variable "custom_domain" {
  description = "A hostname bound to the public edge with an Azure-managed certificate, and that certificate's resource name in the Container Apps environment. Its https origin is added to the API's CORS list. Null binds none."
  type = object({
    name             = string
    certificate_name = string
  })
  default = null
}

variable "allowed_ingress_cidrs" {
  description = "IPv4 CIDR ranges allowed to reach the public edge, e.g. an office address as \"203.0.113.42/32\". Intended for locking non-prod environments to the team; unusable on an environment with real users. Empty (the default) leaves ingress open to the internet; any entry turns it into an allow-list and denies everything else."
  type        = list(string)
  default     = []
}

variable "acs" {
  description = "The Azure Communication Services resource that carries mail, and its email service, in an existing resource group. Terraform owns them and reads the connection string and sender address from them. null (the default) turns mail off: the app starts and drops messages instead of refusing to boot, and there is no bounce alert or delivery-report subscription."
  type = object({
    resource_group_name        = string
    communication_service_name = string
    email_service_name         = string
  })
  default = null
}

variable "messaging_enabled" {
  description = "Enable end-to-end encrypted messaging in the backend."
  type        = bool
  default     = true
}

variable "captcha_enabled" {
  description = "Enable captcha verification in backend."
  type        = bool
  default     = true
}

variable "captcha_secret" {
  description = "Captcha secret used by the backend (server-side verification)."
  type        = string
  sensitive   = true
  default     = ""
}

variable "push_vapid_public_key" {
  description = "Public half of the VAPID key pair that signs Web Push requests. Empty turns browser notifications off."
  type        = string
  default     = ""
}

variable "push_vapid_private_key" {
  description = "Private half of the VAPID key pair, base64url. Stored in Key Vault. Empty turns browser notifications off."
  type        = string
  sensitive   = true
  default     = ""
}

variable "push_vapid_subject" {
  description = "Contact for the push services, a mailto: or https: address. Empty turns browser notifications off."
  type        = string
  default     = ""
}

variable "push_fcm_credentials" {
  description = "Firebase service-account key (JSON) the API uses to send Android notifications. Stored in Key Vault. Empty turns them off."
  type        = string
  sensitive   = true
  default     = ""
}

variable "attachment_retention_days" {
  description = "How long a deleted attachment blob stays recoverable. Null - the default - ties it to postgres_backup_retention_days, so the database and the blobs can be restored to the same instant; there is no foreign key between the two stores and nothing else keeps their recovery windows aligned. Set a number only to break that tie on purpose. Azure allows 1-365 here, against a Postgres maximum of 35."
  type        = number
  default     = null
}

variable "backup_location" {
  description = "Region for the database dumps. Poland Central has no paired region, and the subscription's policy allows only polandcentral, norwayeast, francecentral, swedencentral and uksouth."
  type        = string
  default     = "swedencentral"

  validation {
    condition     = lower(replace(var.backup_location, " ", "")) != lower(replace(var.location, " ", ""))
    error_message = "backup_location must not be the database's own region; the point of the copy is to survive that region."
  }
}

variable "storage_replication_type" {
  description = "Replication for the task-attachment storage account. GRS keeps a copy in the paired region and is what an environment holding somebody's files should have; dev and uat set LRS. Unlike the Postgres geo-redundancy flag, Azure lets this be changed later."
  type        = string
  default     = "GRS"
}

variable "alert_email" {
  description = "Optional email address to receive Azure Monitor alerts. If empty, alerts are not created."
  type        = string
  default     = ""
}

variable "monthly_budget" {
  description = "Monthly cost budget for the application, backup and mail resource groups together, in the subscription's billing currency. Owners and alert_email are mailed at 50, 80 and 100% of actual spend and when the forecast crosses 100%. Null creates no budget."
  type        = number
  default     = null

  validation {
    condition     = var.monthly_budget == null || try(var.monthly_budget > 0, false)
    error_message = "monthly_budget must be a positive amount, or null for no budget."
  }
}
variable "postgres_sku_name" {
  description = "Compute SKU for the Postgres flexible server. Burstable (B_) tiers throttle once CPU credits run out and cannot run high availability."
  type        = string
  default     = "B_Standard_B1ms"
}

variable "postgres_storage_mb" {
  description = "Storage allocated to the Postgres flexible server. Azure can only grow this, never shrink it."
  type        = number
  default     = 32768
}

variable "postgres_zone" {
  description = "Availability zone hosting the Postgres primary. Set to null in regions without availability zones."
  type        = string
  default     = "1"
}

variable "postgres_high_availability_mode" {
  description = "Postgres high availability: ZoneRedundant, SameZone, or null for no standby. Requires a GP_ or MO_ postgres_sku_name."
  type        = string
  default     = null
}

variable "postgres_standby_availability_zone" {
  description = "Availability zone for the Postgres high availability standby. Must differ from postgres_zone under ZoneRedundant; null lets Azure pick."
  type        = string
  default     = null
}

variable "postgres_backup_retention_days" {
  description = "Days of point-in-time restore kept for the database. 7 (Azure's default) is a week to notice a bad migration; prod should buy more."
  type        = number
  default     = 7
}

variable "postgres_geo_redundant_backup_enabled" {
  description = "Replicate Postgres backups to the paired region. Azure fixes this at create time, so turning it on later replaces the server — decide it before an environment carries real data."
  type        = bool
  default     = false
}

variable "postgres_password_auth_enabled" {
  description = "Whether the server still accepts the psqladmin password. Turn it off in a later apply than the one that first runs the roles job, which needs the password to hand psqladmin's tables to kanban_owner."
  type        = bool
  default     = true
}

variable "owner_tag" {
  description = "Value of the `owner` tag on every resource - a team or a person accountable for the environment. Cost reports and policy both group on it, so an empty value is worse than a rough one."
  type        = string
  default     = "unassigned"
}

variable "extra_tags" {
  description = "Additional tags merged over the standard set. Use for cost-centre or ticket references that only apply to one environment."
  type        = map(string)
  default     = {}
}

variable "ingress_trusted_proxy_count" {
  description = "How many X-Forwarded-For entries are appended between the browser and the API, counted from the API outwards. Three since the container split - the web app's ingress appends the client, nginx appends that ingress's envoy (100.100.x.x), and the API's internal ingress appends nginx - and four if Front Door is ever put in front. One too few keys every rate-limit bucket and every signed-in device on the envoy address, which is one shared bucket for the entire internet, with nothing logged and nothing failing. The app reads the X-Forwarded-For entry this many places from the right and ignores everything to its left, which is the part a client can forge. Set to 0 to ignore the header entirely."
  type        = number
  default     = 3

  validation {
    condition     = var.ingress_trusted_proxy_count >= 0 && floor(var.ingress_trusted_proxy_count) == var.ingress_trusted_proxy_count
    error_message = "ingress_trusted_proxy_count must be a non-negative whole number."
  }
}

variable "mail_delivery_report_key" {
  description = "Shared key in the URL Azure Event Grid calls to report what became of a sent message. Empty (the default) means the webhook is closed - MailDeliveryReportController answers 404 to everything and no Event Grid subscription is created. Set it, together with acs_communication_service_id, to have delivery outcomes written back onto email_outbox rows. Generate one: `openssl rand -hex 32`."
  type        = string
  sensitive   = true
  default     = ""
}

variable "rbac_propagation_delay" {
  description = "How long an apply waits after granting a role before using it, e.g. \"60s\" or \"3m\". Azure accepts a role assignment before it is usable at the data plane and offers nothing to wait on, so every value here is a guess; raise it if an apply on this tenant has ever failed with a 403 on a permission it had just granted itself."
  type        = string
  default     = "60s"
}

variable "terraform_operator_object_id" {
  description = "Entra object id of the person who applies this configuration. Unset means the caller, which is right for an apply; the drift sweep plans as a different identity and sets it so the vault's role assignment does not read as drift."
  type        = string
  nullable    = true
  default     = null
}

variable "key_vault_runner_ips" {
  description = "Addresses the drift workflow adds to the vault firewall for the length of one plan. Always empty outside that workflow."
  type        = list(string)
  default     = []
}

variable "monitoring_enabled" {
  description = "Create the Prometheus VM. The API's push is a separate switch, because the VM must be configured before anything pushes to it."
  type        = bool
  default     = false
}

variable "monitoring_nat_gateway_enabled" {
  description = "Route the monitoring VM's outbound traffic (apt, GitHub) through a NAT gateway, which costs a gateway and a public IP by the hour. Only takes effect with monitoring_enabled. Leave off while Azure's default outbound access still works for the subnet."
  type        = bool
  default     = false
}

variable "monitoring_vm_size" {
  type    = string
  default = "Standard_B2ls_v2"
}

variable "monitoring_operator_object_ids" {
  description = "Entra object ids, people or groups, allowed to configure the monitoring VM through Run Command."
  type        = list(string)
  default     = []
}

variable "grafana_image_tag" {
  description = "Commit to run Grafana from. Unset means app_image_tag, which is what CD builds every image at."
  type        = string
  nullable    = true
  default     = null
}

variable "grafana_custom_domain" {
  description = "Hostname bound to Grafana with a managed certificate, and that certificate's name. Null until DNS points at the app."
  type = object({
    name             = string
    certificate_name = string
  })
  nullable = true
  default  = null
}

variable "api_otlp_export_enabled" {
  description = "Push the API's metrics to the monitoring VM. Turn it on only once the VM has been configured and has published its CA."
  type        = bool
  default     = false

  validation {
    condition     = !var.api_otlp_export_enabled || var.monitoring_enabled
    error_message = "api_otlp_export_enabled needs monitoring_enabled: there is no VM to push to."
  }
}
