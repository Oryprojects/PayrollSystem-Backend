-- V98: Seed default company registered address if null or empty

UPDATE company_settings
SET address = 'D.No 25/11/123, Savithri Nagar 3rd Street'
WHERE address IS NULL OR TRIM(address) = '';

UPDATE company_settings
SET address_line2 = 'Vedayapalem'
WHERE address_line2 IS NULL OR TRIM(address_line2) = '';

UPDATE company_settings
SET city = 'Nellore'
WHERE city IS NULL OR TRIM(city) = '';

UPDATE company_settings
SET state_name = 'Andhra Pradesh'
WHERE state_name IS NULL OR TRIM(state_name) = '';

UPDATE company_settings
SET pincode = '524004'
WHERE pincode IS NULL OR TRIM(pincode) = '';

UPDATE company_settings
SET country = 'India'
WHERE country IS NULL OR TRIM(country) = '';
