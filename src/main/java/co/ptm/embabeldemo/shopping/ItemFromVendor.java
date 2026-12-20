package co.ptm.embabeldemo.shopping;

public record ItemFromVendor(
    Vendor vendor,
    Item item,
    Double price,
    String urlLink,
    ShoppingLocation checkedLocation,
    String availabilityEvidence,
    String availabilitySourceUrl) {}
