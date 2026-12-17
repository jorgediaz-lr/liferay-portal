/**
 * SPDX-FileCopyrightText: (c) 2023 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.address.internal.util;

import com.liferay.counter.kernel.service.CounterLocalService;
import com.liferay.petra.string.StringBundler;
import com.liferay.portal.kernel.dao.jdbc.AutoBatchPreparedStatementUtil;
import com.liferay.portal.kernel.exception.PortalException;
import com.liferay.portal.kernel.json.JSONArray;
import com.liferay.portal.kernel.json.JSONFactoryUtil;
import com.liferay.portal.kernel.json.JSONObject;
import com.liferay.portal.kernel.language.LanguageUtil;
import com.liferay.portal.kernel.log.Log;
import com.liferay.portal.kernel.log.LogFactoryUtil;
import com.liferay.portal.kernel.model.Company;
import com.liferay.portal.kernel.model.Country;
import com.liferay.portal.kernel.model.Region;
import com.liferay.portal.kernel.model.RegionLocalization;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.service.CountryLocalService;
import com.liferay.portal.kernel.service.ServiceContext;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.kernel.uuid.PortalUUIDUtil;

import java.io.InputStream;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author João Victor Alves
 */
public class CompanyCountriesUtil {

	public static void addCountry(
			Company company, CounterLocalService counterLocalService,
			JSONObject countryJSONObject,
			CountryLocalService countryLocalService, Connection connection)
		throws Exception {

		try {
			Country country = _addCountry(
				company, countryJSONObject, countryLocalService);

			processCountryRegions(country, connection, counterLocalService);
		}
		catch (PortalException portalException) {
			_log.error(portalException);
		}
	}

	public static JSONArray getJSONArray(String path) throws Exception {
		ClassLoader classLoader = CompanyCountriesUtil.class.getClassLoader();

		try (InputStream inputStream = classLoader.getResourceAsStream(path)) {
			if (inputStream == null) {
				return null;
			}

			return JSONFactoryUtil.createJSONArray(
				StringUtil.read(inputStream));
		}
	}

	public static void populateCompanyCountries(
			Company company, CounterLocalService counterLocalService,
			CountryLocalService countryLocalService, Connection connection)
		throws Exception {

		int count = countryLocalService.getCompanyCountriesCount(
			company.getCompanyId());

		if (count > 0) {
			if (_log.isDebugEnabled()) {
				_log.debug(
					StringBundler.concat(
						"Skipping country initialization. Countries are ",
						"already initialized for company ",
						company.getCompanyId(), "."));
			}

			return;
		}

		updateRegionCounter(connection, counterLocalService);
		updateRegionLocalizationCounter(connection, counterLocalService);

		if (_log.isDebugEnabled()) {
			_log.debug(
				"Initializing countries for company " + company.getCompanyId());
		}

		JSONArray countriesJSONArray = getJSONArray(
			"com/liferay/address/dependencies/countries.json");

		boolean addRegionsTogether = Boolean.getBoolean(
			"company.creation.improvement.3");

		List<Country> countries = new ArrayList<>();

		for (int i = 0; i < countriesJSONArray.length(); i++) {
			JSONObject countryJSONObject = countriesJSONArray.getJSONObject(i);

			try {
				if (addRegionsTogether) {
					countries.add(
						_addCountry(
							company, countryJSONObject, countryLocalService));
				}
				else {
					addCountry(
						company, counterLocalService, countryJSONObject,
						countryLocalService, connection);
				}
			}
			catch (Exception exception) {
				_log.error(exception);
			}
		}

		_addRegions(
			company.getCompanyId(), connection, counterLocalService, countries);
	}

	public static void processCountryRegions(
			Country country, Connection connection,
			CounterLocalService counterLocalService)
		throws Exception {

		String a2 = country.getA2();

		String path =
			"com/liferay/address/dependencies/regions/" + a2 + ".json";

		JSONArray regionsJSONArray = getJSONArray(path);

		if (regionsJSONArray == null) {
			return;
		}

		if (_log.isDebugEnabled()) {
			_log.debug("Regions found for country " + a2);
		}

		if (regionsJSONArray.length() == 0) {
			return;
		}

		try (PreparedStatement regionPreparedStatement =
				AutoBatchPreparedStatementUtil.autoBatch(
					connection,
					StringBundler.concat(
						"insert into Region (mvccVersion, ctCollectionId, ",
						"uuid_, externalReferenceCode, regionId, companyId, ",
						"userId, createDate, modifiedDate, countryId, ",
						"active_, name, position, regionCode)",
						"values (0, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)"));
			PreparedStatement regionLocalizationPreparedStatement =
				AutoBatchPreparedStatementUtil.autoBatch(
					connection,
					StringBundler.concat(
						"insert into RegionLocalization (mvccVersion, ",
						"ctCollectionId, regionLocalizationId, companyId, ",
						"regionId, languageId, title) values (0, 0, ?, ?, ?, ",
						"?, ?)"))) {

			int length = regionsJSONArray.length();

			long startRegionId =
				counterLocalService.increment(Region.class.getName(), length) -
					length;

			List<RegionLocalizationData> regionLocalizationDataList =
				new ArrayList<>();

			for (int i = 0; i < length; i++) {
				JSONObject regionJSONObject = regionsJSONArray.getJSONObject(i);

				long regionId = startRegionId + i + 1;

				_addRegionBatch(
					regionPreparedStatement, country.getCompanyId(),
					country.getCountryId(),
					country.getA2() + "_" +
						regionJSONObject.getString("regionCode"),
					regionJSONObject.getString("name"),
					regionJSONObject.getString("regionCode"), regionId,
					country.getUserId());

				JSONObject localizationsJSONObject =
					regionJSONObject.getJSONObject("localizations");

				if (localizationsJSONObject == null) {
					for (Locale locale :
							LanguageUtil.getCompanyAvailableLocales(
								country.getCompanyId())) {

						regionLocalizationDataList.add(
							new RegionLocalizationData(
								LanguageUtil.getLanguageId(locale), regionId,
								regionJSONObject.getString("name")));
					}
				}
				else {
					for (String key : localizationsJSONObject.keySet()) {
						regionLocalizationDataList.add(
							new RegionLocalizationData(
								key, regionId,
								localizationsJSONObject.getString(key)));
					}
				}
			}

			long regionLocalizationId = counterLocalService.increment(
				RegionLocalization.class.getName(),
				regionLocalizationDataList.size());

			long startRegionLocalizationId =
				regionLocalizationId - regionLocalizationDataList.size();

			for (RegionLocalizationData regionLocalizationData :
					regionLocalizationDataList) {

				_addRegionLocalizationBatch(
					regionLocalizationPreparedStatement, country.getCompanyId(),
					regionLocalizationData._languageId,
					regionLocalizationData._regionId,
					++startRegionLocalizationId, regionLocalizationData._title);
			}

			regionPreparedStatement.executeBatch();

			regionLocalizationPreparedStatement.executeBatch();
		}
		catch (Exception exception) {
			_log.error(exception);
		}
	}

	public static void updateRegionCounter(
			Connection connection, CounterLocalService counterLocalService)
		throws Exception {

		_updateCounter(
			Region.class.getName(), connection, counterLocalService, "regionId",
			"Region");
	}

	public static void updateRegionLocalizationCounter(
			Connection connection, CounterLocalService counterLocalService)
		throws Exception {

		_updateCounter(
			RegionLocalization.class.getName(), connection, counterLocalService,
			"regionLocalizationId", "RegionLocalization");
	}

	private static Country _addCountry(
			Company company, JSONObject countryJSONObject,
			CountryLocalService countryLocalService)
		throws Exception {

		ServiceContext serviceContext = new ServiceContext();

		serviceContext.setCompanyId(company.getCompanyId());

		User guestUser = company.getGuestUser();

		serviceContext.setUserId(guestUser.getUserId());

		Country country = countryLocalService.addCountry(
			null, countryJSONObject.getString("a2"),
			countryJSONObject.getString("a3"), true, true,
			countryJSONObject.getString("idd"),
			countryJSONObject.getString("name"),
			countryJSONObject.getString("number"), 0, true, false,
			countryJSONObject.getBoolean("zipRequired"), serviceContext);

		Map<String, String> titleMap = new HashMap<>();

		for (Locale locale :
				LanguageUtil.getCompanyAvailableLocales(
					company.getCompanyId())) {

			titleMap.put(
				LanguageUtil.getLanguageId(locale), country.getName(locale));
		}

		countryLocalService.updateCountryLocalizations(country, titleMap);

		return country;
	}

	private static void _addRegionBatch(
			PreparedStatement preparedStatement, long companyId, long countryId,
			String externalReferenceCode, String name, String regionCode,
			long regionId, long userId)
		throws SQLException {

		preparedStatement.setString(1, PortalUUIDUtil.generate());
		preparedStatement.setString(2, externalReferenceCode);
		preparedStatement.setLong(3, regionId);
		preparedStatement.setLong(4, companyId);
		preparedStatement.setLong(5, userId);
		preparedStatement.setDate(6, new Date(System.currentTimeMillis()));
		preparedStatement.setDate(7, new Date(System.currentTimeMillis()));
		preparedStatement.setLong(8, countryId);
		preparedStatement.setBoolean(9, true);
		preparedStatement.setString(10, name);
		preparedStatement.setString(11, regionCode);

		preparedStatement.addBatch();
	}

	private static void _addRegionLocalizationBatch(
			PreparedStatement preparedStatement, long companyId,
			String languageId, long regionId, long regionLocalizationId,
			String title)
		throws SQLException {

		preparedStatement.setLong(1, regionLocalizationId);
		preparedStatement.setLong(2, companyId);
		preparedStatement.setLong(3, regionId);
		preparedStatement.setString(4, languageId);
		preparedStatement.setString(5, title);

		preparedStatement.addBatch();
	}

	private static void _addRegions(
		long companyId, Connection connection,
		CounterLocalService counterLocalService, List<Country> countries) {

		List<RegionData> regionDataList = new ArrayList<>();

		int regionLocalizationsCount = 0;

		for (Country country : countries) {

			// A country with a wrong file must not prevent the regions of the
			// other countries from being added

			try {
				for (RegionData regionData :
						_getRegionDataList(companyId, country)) {

					regionDataList.add(regionData);

					regionLocalizationsCount += regionData._titleMap.size();
				}
			}
			catch (Exception exception) {
				_log.error(
					"Unable to get the regions of country " + country.getA2(),
					exception);
			}
		}

		if (regionDataList.isEmpty()) {
			return;
		}

		try (PreparedStatement regionPreparedStatement =
				AutoBatchPreparedStatementUtil.autoBatch(
					connection,
					StringBundler.concat(
						"insert into Region (mvccVersion, ctCollectionId, ",
						"uuid_, externalReferenceCode, regionId, companyId, ",
						"userId, createDate, modifiedDate, countryId, ",
						"active_, name, position, regionCode)",
						"values (0, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)"));
			PreparedStatement regionLocalizationPreparedStatement =
				AutoBatchPreparedStatementUtil.autoBatch(
					connection,
					StringBundler.concat(
						"insert into RegionLocalization (mvccVersion, ",
						"ctCollectionId, regionLocalizationId, companyId, ",
						"regionId, languageId, title) values (0, 0, ?, ?, ?, ",
						"?, ?)"))) {

			long regionId =
				counterLocalService.increment(
					Region.class.getName(), regionDataList.size()) -
						regionDataList.size();
			long regionLocalizationId =
				counterLocalService.increment(
					RegionLocalization.class.getName(),
					regionLocalizationsCount) - regionLocalizationsCount;

			for (RegionData regionData : regionDataList) {
				Country country = regionData._country;

				regionId++;

				_addRegionBatch(
					regionPreparedStatement, companyId, country.getCountryId(),
					country.getA2() + "_" + regionData._regionCode,
					regionData._name, regionData._regionCode, regionId,
					country.getUserId());

				for (Map.Entry<String, String> entry :
						regionData._titleMap.entrySet()) {

					regionLocalizationId++;

					_addRegionLocalizationBatch(
						regionLocalizationPreparedStatement, companyId,
						entry.getKey(), regionId, regionLocalizationId,
						entry.getValue());
				}
			}

			regionPreparedStatement.executeBatch();

			regionLocalizationPreparedStatement.executeBatch();
		}
		catch (Exception exception) {
			_log.error(
				"Unable to add the regions of company " + companyId, exception);
		}
	}

	private static List<RegionData> _getRegionDataList(
			long companyId, Country country)
		throws Exception {

		List<RegionData> regionDataList = new ArrayList<>();

		JSONArray regionsJSONArray = getJSONArray(
			"com/liferay/address/dependencies/regions/" + country.getA2() +
				".json");

		if (regionsJSONArray == null) {
			return regionDataList;
		}

		for (int i = 0; i < regionsJSONArray.length(); i++) {
			JSONObject regionJSONObject = regionsJSONArray.getJSONObject(i);

			String name = regionJSONObject.getString("name");

			Map<String, String> titleMap = new LinkedHashMap<>();

			JSONObject localizationsJSONObject = regionJSONObject.getJSONObject(
				"localizations");

			if (localizationsJSONObject == null) {
				for (Locale locale :
						LanguageUtil.getCompanyAvailableLocales(companyId)) {

					titleMap.put(LanguageUtil.getLanguageId(locale), name);
				}
			}
			else {
				for (String key : localizationsJSONObject.keySet()) {
					titleMap.put(key, localizationsJSONObject.getString(key));
				}
			}

			regionDataList.add(
				new RegionData(
					country, name, regionJSONObject.getString("regionCode"),
					titleMap));
		}

		return regionDataList;
	}

	private static void _updateCounter(
			String className, Connection connection,
			CounterLocalService counterLocalService, String primaryKey,
			String tableName)
		throws Exception {

		try (PreparedStatement preparedStatement = connection.prepareStatement(
				"select currentId from Counter where name = ?")) {

			preparedStatement.setString(1, className);

			long currentId = 0;

			try (ResultSet resultSet1 = preparedStatement.executeQuery()) {
				if (resultSet1.next()) {
					currentId = resultSet1.getLong("currentId");
				}
			}

			try (Statement statement = connection.createStatement();

				ResultSet resultSet2 = statement.executeQuery(
					StringBundler.concat(
						"select max(", primaryKey, ") from ", tableName))) {

				if (resultSet2.next()) {
					long increment = Math.max(
						0, resultSet2.getLong(1) - currentId);

					if (increment > 0) {
						counterLocalService.increment(
							className, (int)increment);
					}
				}
			}
		}
	}

	private static final Log _log = LogFactoryUtil.getLog(
		CompanyCountriesUtil.class);

	private static class RegionData {

		private RegionData(
			Country country, String name, String regionCode,
			Map<String, String> titleMap) {

			_country = country;
			_name = name;
			_regionCode = regionCode;
			_titleMap = titleMap;
		}

		private final Country _country;
		private final String _name;
		private final String _regionCode;
		private final Map<String, String> _titleMap;

	}

	private static class RegionLocalizationData {

		private RegionLocalizationData(
			String languageId, long regionId, String title) {

			_languageId = languageId;
			_regionId = regionId;
			_title = title;
		}

		private final String _languageId;
		private final long _regionId;
		private final String _title;

	}

}