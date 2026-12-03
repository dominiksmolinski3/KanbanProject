locals {
  vnet_address_space     = "10.0.0.0/16"
  backend_subnet_cidr    = "10.0.0.0/23"
  db_subnet_cidr         = "10.0.2.0/24"
  pe_subnet_cidr         = "10.0.3.0/28"
  storage_subnet_cidr    = "10.0.3.16/28"
  redis_subnet_cidr      = "10.0.3.32/28"
  monitoring_subnet_cidr = "10.0.3.48/28"
}

resource "azurerm_virtual_network" "main" {
  tags                = var.tags
  name                = "vnet-${var.env}"
  address_space       = [local.vnet_address_space]
  location            = var.location
  resource_group_name = var.resource_group_name
}

resource "azurerm_subnet" "backend" {
  name                 = "snet-backend-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.backend_subnet_cidr]

  service_endpoint {
    service = "Microsoft.Storage.Global"
  }

  delegation {
    name = "cae"
    service_delegation {
      name = "Microsoft.App/environments"
      actions = [
        "Microsoft.Network/virtualNetworks/subnets/join/action",
      ]
    }
  }
}

resource "azurerm_subnet" "private_endpoints" {
  name                 = "snet-pe-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.pe_subnet_cidr]

  private_endpoint_network_policies = "NetworkSecurityGroupEnabled"
}

resource "azurerm_subnet" "storage" {
  name                 = "snet-storage-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.storage_subnet_cidr]

  private_endpoint_network_policies = "NetworkSecurityGroupEnabled"
}

resource "azurerm_subnet" "redis" {
  name                 = "snet-redis-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.redis_subnet_cidr]

  private_endpoint_network_policies = "NetworkSecurityGroupEnabled"
}

resource "azurerm_subnet" "monitoring" {
  name                 = "snet-monitoring-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.monitoring_subnet_cidr]

  service_endpoint {
    service = "Microsoft.Storage.Global"
  }
}

resource "azurerm_subnet" "db" {
  name                 = "snet-db-${var.env}"
  resource_group_name  = var.resource_group_name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = [local.db_subnet_cidr]

  # Flexible Server uploads its WAL through this endpoint; Azure adds it and warns against removing it.
  service_endpoint {
    service = "Microsoft.Storage"
  }

  delegation {
    name = "fs"
    service_delegation {
      name = "Microsoft.DBforPostgreSQL/flexibleServers"
      actions = [
        "Microsoft.Network/virtualNetworks/subnets/join/action",
      ]
    }
  }
}

resource "azurerm_container_app_environment" "main" {
  tags                       = var.tags
  name                       = "cae-${var.env}"
  location                   = var.location
  resource_group_name        = var.resource_group_name
  infrastructure_subnet_id   = azurerm_subnet.backend.id
  logs_destination           = "log-analytics"
  log_analytics_workspace_id = var.log_analytics_workspace_id
  mutual_tls_enabled         = true

  workload_profile {
    name                  = "Consumption"
    workload_profile_type = "Consumption"
  }
}

resource "azurerm_public_ip" "monitoring_egress" {
  count               = var.monitoring_nat_gateway_enabled ? 1 : 0
  tags                = var.tags
  name                = "pip-nat-monitoring-${var.env}"
  location            = var.location
  resource_group_name = var.resource_group_name
  allocation_method   = "Static"
  sku                 = "Standard"
}

resource "azurerm_nat_gateway" "monitoring" {
  count               = var.monitoring_nat_gateway_enabled ? 1 : 0
  tags                = var.tags
  name                = "nat-monitoring-${var.env}"
  location            = var.location
  resource_group_name = var.resource_group_name
  sku_name            = "Standard"
}

resource "azurerm_nat_gateway_public_ip_association" "monitoring" {
  count                = var.monitoring_nat_gateway_enabled ? 1 : 0
  nat_gateway_id       = azurerm_nat_gateway.monitoring[0].id
  public_ip_address_id = azurerm_public_ip.monitoring_egress[0].id
}

resource "azurerm_subnet_nat_gateway_association" "monitoring" {
  count          = var.monitoring_nat_gateway_enabled ? 1 : 0
  subnet_id      = azurerm_subnet.monitoring.id
  nat_gateway_id = azurerm_nat_gateway.monitoring[0].id
}
